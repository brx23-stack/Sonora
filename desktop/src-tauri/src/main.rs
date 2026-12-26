// No console window behind the app on Windows.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod library;
mod online;
#[cfg(windows)]
mod taskbar;
mod tools;

use library::Song;
use percent_encoding::percent_decode_str;
use serde_json::Value;
use sha1::{Digest, Sha1};
use std::collections::{BTreeSet, HashMap, HashSet};
use std::fs;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::Duration;
use tauri::http::{Request, Response};
use tauri::{AppHandle, Emitter, Manager, State, WebviewUrl, WebviewWindowBuilder, WindowEvent};
use tauri_plugin_dialog::DialogExt;

const REPO: &str = "https://github.com/brx23-stack/Sonora";

struct App {
    /// The same folder the earlier version used, so playlists carry over.
    data: PathBuf,
    music: PathBuf,
    videos: PathBuf,
    /// Only songs that have been listed can be read by the window.
    known: Mutex<HashSet<String>>,
    cache: Mutex<HashMap<String, Song>>,
    waiting: Mutex<Vec<PathBuf>>,
    ready: AtomicBool,
    jobs: tools::Jobs,
    tools: tools::Tools,
    /// Song id -> where its audio is, for the songs that were opened from a search.
    streams: Mutex<HashMap<String, String>>,
}

type Shared<'a> = State<'a, App>;

fn text<E: std::fmt::Display>(e: E) -> String { e.to_string() }

// Written to a temporary file first, so a crash can't leave half a file.
fn write_atomic(file: &Path, contents: &[u8]) -> Result<(), String> {
    fs::create_dir_all(file.parent().ok_or("no folder")?).map_err(text)?;
    let temp = file.with_extension("tmp");
    fs::write(&temp, contents).map_err(text)?;
    fs::rename(&temp, file).map_err(text)
}

impl App {
    fn data_file(&self) -> PathBuf { self.data.join("sonora.json") }
    fn cache_file(&self) -> PathBuf { self.data.join("library-cache-2.json") }
    fn lyrics_file(&self, song: &str) -> PathBuf {
        let name: String = Sha1::digest(song.as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
        self.data.join("lyrics").join(name + ".lrc")
    }
    fn is_known(&self, path: &str) -> bool { self.known.lock().unwrap().contains(path) }

    fn read_songs(&self, files: &BTreeSet<PathBuf>) -> Vec<Song> {
        let mut cache = self.cache.lock().unwrap();
        let songs = library::read(files, &mut cache);
        self.known.lock().unwrap().extend(songs.iter().map(|s| s.path.clone()));
        if let Ok(json) = serde_json::to_vec(&*cache) {
            write_atomic(&self.cache_file(), &json).ok();
        }
        songs
    }
}

fn audio_arguments(args: &[String], folder: &Path) -> Vec<PathBuf> {
    args.iter()
        .skip(1)
        .filter(|a| !a.starts_with('-'))
        .map(|a| folder.join(a))
        .filter(|p| library::is_audio(p) && p.is_file())
        .collect()
}

// ---- Saved data ----

#[tauri::command(async)]
fn load(app: Shared) -> Value {
    let saved = match fs::read(app.data_file()) {
        Ok(bytes) => match serde_json::from_slice::<Value>(&bytes) {
            Ok(value) => Some(value),
            Err(_) => {
                // Keep a damaged file instead of overwriting the playlists in it.
                fs::copy(app.data_file(), app.data.join("sonora.json.damaged")).ok();
                None
            }
        },
        Err(_) => None,
    };
    if let Some(files) = saved.as_ref().and_then(|v| v["files"].as_array()) {
        app.known.lock().unwrap().extend(files.iter().filter_map(|f| f.as_str()).map(String::from));
    }
    serde_json::json!({ "saved": saved, "musicFolder": app.music, "version": env!("CARGO_PKG_VERSION") })
}

#[tauri::command(async)]
fn save(app: Shared, data: Value) -> Result<(), String> {
    write_atomic(&app.data_file(), &serde_json::to_vec(&data).map_err(text)?)
}

// ---- Library ----

#[tauri::command(async)]
fn scan(app: Shared, folders: Vec<String>, files: Vec<String>) -> Vec<Song> {
    app.read_songs(&library::find(&folders, &files))
}

#[tauri::command(async)]
fn add_paths(app: Shared, paths: Vec<String>) -> Vec<Song> {
    // Dropped folders are searched too.
    let (folders, files): (Vec<String>, Vec<String>) = paths.into_iter().partition(|p| Path::new(p).is_dir());
    app.read_songs(&library::find(&folders, &files))
}

#[tauri::command(async)]
fn ready(app: Shared) -> Vec<Song> {
    app.ready.store(true, Ordering::SeqCst);
    let files: BTreeSet<PathBuf> = app.waiting.lock().unwrap().drain(..).collect();
    app.read_songs(&files)
}

#[tauri::command(async)]
fn pick_folder(handle: AppHandle) -> Option<String> {
    handle.dialog().file().blocking_pick_folder()?.into_path().ok().map(|p| p.to_string_lossy().into_owned())
}

#[tauri::command(async)]
fn pick_files(handle: AppHandle, app: Shared) -> Vec<Song> {
    let picked = handle.dialog().file().add_filter("Audio", &library::EXTENSIONS).blocking_pick_files().unwrap_or_default();
    let files: BTreeSet<PathBuf> = picked.into_iter().filter_map(|f| f.into_path().ok()).filter(|p| library::is_audio(p)).collect();
    app.read_songs(&files)
}

fn open_with_system(target: &std::ffi::OsStr) {
    let program = if cfg!(windows) { "explorer" } else { "xdg-open" };
    std::process::Command::new(program).arg(target).spawn().ok();
}

#[tauri::command(async)]
fn show_in_folder(app: Shared, path: String) {
    if !app.is_known(&path) && !Path::new(&path).starts_with(&app.videos) {
        return;
    }
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        std::process::Command::new("explorer").raw_arg(format!("/select,\"{path}\"")).spawn().ok();
    }
    #[cfg(not(windows))]
    if let Some(folder) = Path::new(&path).parent() {
        open_with_system(folder.as_os_str());
    }
}

/// Only Sonora's own pages can be opened from the window.
#[tauri::command(async)]
fn open_link(target: String) {
    let url = match target.as_str() {
        "repo" => REPO.to_string(),
        "profile" => "https://github.com/brx23-stack".to_string(),
        "releases" => format!("{REPO}/releases/tag/latest"),
        _ => return,
    };
    open_with_system(url.as_ref());
}

// ---- Backup ----

#[tauri::command(async)]
fn export_backup(handle: AppHandle, text: String) -> bool {
    let target = handle.dialog().file().add_filter("Backup", &["json"]).set_file_name("sonora-backup.json").blocking_save_file();
    target.and_then(|t| t.into_path().ok()).is_some_and(|path| fs::write(path, text).is_ok())
}

#[tauri::command(async)]
fn import_backup(handle: AppHandle) -> Option<String> {
    let path = handle.dialog().file().add_filter("Backup", &["json"]).blocking_pick_file()?.into_path().ok()?;
    fs::read_to_string(path).ok()
}

// ---- Lyrics ----

#[tauri::command(async)]
fn lyrics_load(app: Shared, song: String) -> Option<String> {
    if let Ok(saved) = fs::read_to_string(app.lyrics_file(&song)) {
        return Some(saved);
    }
    // A .lrc file next to the song also counts.
    if !app.is_known(&song) {
        return None;
    }
    fs::read_to_string(Path::new(&song).with_extension("lrc")).ok()
}

#[tauri::command(async)]
fn lyrics_search(query: String) -> Result<Value, String> {
    ureq::get("https://lrclib.net/api/search")
        .query("q", &query)
        .set("User-Agent", "Sonora desktop music player")
        .timeout(Duration::from_secs(15))
        .call()
        .map_err(text)?
        .into_json()
        .map_err(text)
}

#[tauri::command(async)]
fn lyrics_save(app: Shared, song: String, text: String) -> Result<(), String> {
    write_atomic(&app.lyrics_file(&song), text.as_bytes())
}

#[tauri::command(async)]
fn lyrics_import(handle: AppHandle, app: Shared, song: String) -> Option<String> {
    let path = handle.dialog().file().add_filter("Lyrics", &["lrc", "txt"]).blocking_pick_file()?.into_path().ok()?;
    let lyrics = fs::read_to_string(path).ok()?;
    write_atomic(&app.lyrics_file(&song), lyrics.as_bytes()).ok()?;
    Some(lyrics)
}

#[tauri::command(async)]
fn lyrics_remove(app: Shared, song: String) {
    fs::remove_file(app.lyrics_file(&song)).ok();
}

// ---- Converter and downloader ----

#[tauri::command(async)]
fn tools_status(app: Shared) -> tools::Status {
    app.tools.status()
}

fn report_setup(handle: &AppHandle) -> impl Fn(&str, u32) + '_ {
    move |name, percent| {
        handle.emit("setup", serde_json::json!({ "name": name, "percent": percent })).ok();
    }
}

#[tauri::command(async)]
fn tools_install(handle: AppHandle, app: Shared, downloader: bool) -> Result<(), String> {
    app.tools.install(downloader, &report_setup(&handle))
}

/// The newest yt-dlp release, if it differs from the one installed.
#[tauri::command(async)]
fn ytdlp_check(app: Shared) -> Result<Option<String>, String> {
    let latest = tools::latest_version()?;
    Ok((app.tools.version().as_deref() != Some(latest.as_str())).then_some(latest))
}

/// True when a newer FFmpeg build is available.
#[tauri::command(async)]
fn ffmpeg_check(app: Shared) -> Result<bool, String> {
    app.tools.ffmpeg_outdated()
}

#[tauri::command(async)]
fn ffmpeg_update(handle: AppHandle, app: Shared) -> Result<(), String> {
    app.tools.install_ffmpeg(&report_setup(&handle))
}

#[tauri::command(async)]
fn ytdlp_update(handle: AppHandle, app: Shared) -> Result<(), String> {
    app.tools.update(&report_setup(&handle))
}

#[tauri::command(async)]
fn online_search(app: Shared, query: String) -> Result<Vec<online::Hit>, String> {
    if !app.tools.has_downloader() {
        return Err("Set up downloads first".into());
    }
    online::search(&app.tools, &query)
}

/// Looks up a song's audio and makes it playable at /stream?p=<id>.
#[tauri::command(async)]
fn online_stream(app: Shared, id: String) -> Result<(), String> {
    let address = online::stream_address(&app.tools, &id)?;
    app.streams.lock().unwrap().insert(id, address);
    Ok(())
}

#[tauri::command(async)]
fn convert(app: Shared, path: String, bitrate: u32) -> Option<Value> {
    if !app.is_known(&path) || !app.tools.has_converter() {
        return None;
    }
    let folder = app.music.join("Sonora");
    let target = tools::convert(&app.tools, Path::new(&path), &folder, bitrate)?;
    Some(serde_json::json!({ "path": target, "folder": folder }))
}

#[tauri::command]
fn download(handle: AppHandle, id: u32, url: String, kind: String, height: u32, playlist: bool) {
    std::thread::spawn(move || {
        let app = handle.state::<App>();
        let folder = if kind == "video" { app.videos.join("Sonora") } else { app.music.join("Sonora") };
        let request = tools::Request { id, url, kind, height, playlist };
        tools::download(&app.tools, &app.jobs, request, &folder, &|progress| {
            handle.emit("download", progress).ok();
        });
    });
}

#[tauri::command(async)]
fn download_cancel(app: Shared, id: u32) {
    app.jobs.cancel(id);
}

// ---- Window ----

#[tauri::command]
#[cfg_attr(not(windows), allow(unused_variables))]
fn playing(handle: AppHandle, title: Option<String>, artist: Option<String>, playing: bool) {
    let Some(window) = handle.get_webview_window("main") else { return };
    let name = match title {
        Some(t) if !t.is_empty() => format!("{t} – {}", artist.unwrap_or_default()),
        _ => "Sonora".into(),
    };
    window.set_title(&name).ok();
    #[cfg(windows)]
    taskbar::update(&window, &handle, playing);
}

#[tauri::command]
fn quit(handle: AppHandle, app: Shared) {
    app.jobs.cancel_all();
    handle.exit(0);
}

// ---- Serving the window, songs and covers ----

fn reply(status: u16, kind: &str, body: Vec<u8>) -> Response<Vec<u8>> {
    Response::builder().status(status).header("Content-Type", kind).body(body).unwrap()
}

fn parameter(request: &Request<Vec<u8>>) -> Option<String> {
    let value = request.uri().query()?.split('&').find_map(|p| p.strip_prefix("p="))?;
    Some(percent_decode_str(value).decode_utf8().ok()?.into_owned())
}

/// The part of a song the player asked for. Big files are sent a few megabytes at a time.
fn serve_media(path: &Path, range: Option<&str>) -> Option<Response<Vec<u8>>> {
    const CHUNK: u64 = 4 * 1024 * 1024;
    let kind = library::mime(path)?;
    let mut file = fs::File::open(path).ok()?;
    let size = file.metadata().ok()?.len();
    let Some((from, to)) = range.and_then(|r| r.strip_prefix("bytes=")).and_then(|r| r.split_once('-')) else {
        let mut body = Vec::new();
        file.read_to_end(&mut body).ok()?;
        return Response::builder().header("Content-Type", kind).header("Accept-Ranges", "bytes").body(body).ok();
    };
    let (start, end) = match (from.parse::<u64>(), to.parse::<u64>()) {
        (Ok(a), Ok(b)) => (a, b.min(size.saturating_sub(1))),
        (Ok(a), Err(_)) => (a, (a + CHUNK - 1).min(size.saturating_sub(1))),
        (Err(_), Ok(n)) => (size.saturating_sub(n), size.saturating_sub(1)),
        _ => return None,
    };
    if start >= size || start > end {
        return Response::builder().status(416).header("Content-Range", format!("bytes */{size}")).body(Vec::new()).ok();
    }
    let mut body = vec![0; (end - start + 1) as usize];
    file.seek(SeekFrom::Start(start)).ok()?;
    file.read_exact(&mut body).ok()?;
    Response::builder()
        .status(206)
        .header("Content-Type", kind)
        .header("Accept-Ranges", "bytes")
        .header("Content-Range", format!("bytes {start}-{end}/{size}"))
        .header("Content-Length", body.len())
        .body(body)
        .ok()
}

fn serve(app: &App, request: &Request<Vec<u8>>) -> Response<Vec<u8>> {
    let page = |kind: &str, body: &'static [u8]| reply(200, kind, body.to_vec());
    let not_found = || reply(404, "text/plain", b"Not found".to_vec());
    match request.uri().path() {
        "/" | "/index.html" => page("text/html", include_bytes!("../../renderer/index.html")),
        "/styles.css" => page("text/css", include_bytes!("../../renderer/styles.css")),
        "/logic.js" => page("text/javascript", include_bytes!("../../renderer/logic.js")),
        "/bridge.js" => page("text/javascript", include_bytes!("../../renderer/bridge.js")),
        "/online.js" => page("text/javascript", include_bytes!("../../renderer/online.js")),
        "/downloads.js" => page("text/javascript", include_bytes!("../../renderer/downloads.js")),
        "/player.js" => page("text/javascript", include_bytes!("../../renderer/player.js")),
        "/app.js" => page("text/javascript", include_bytes!("../../renderer/app.js")),
        "/eightd-worklet.js" => page("text/javascript", include_bytes!("../../renderer/eightd-worklet.js")),
        "/stream" => {
            let url = parameter(request).and_then(|id| app.streams.lock().unwrap().get(&id).cloned());
            let Some(url) = url else { return reply(403, "text/plain", b"Not allowed".to_vec()) };
            let range = request.headers().get("range").and_then(|v| v.to_str().ok());
            match online::fetch_part(&url, range) {
                Some(part) => Response::builder().status(206).header("Content-Type", part.kind)
                    .header("Accept-Ranges", "bytes").header("Content-Range", part.range).body(part.body).unwrap(),
                None => not_found(),
            }
        }
        route @ ("/media" | "/art") => {
            let Some(path) = parameter(request).filter(|p| app.is_known(p)) else {
                return reply(403, "text/plain", b"Not allowed".to_vec());
            };
            if route == "/art" {
                return library::cover(Path::new(&path)).map(|(body, kind)| reply(200, &kind, body)).unwrap_or_else(not_found);
            }
            let range = request.headers().get("range").and_then(|v| v.to_str().ok());
            serve_media(Path::new(&path), range).unwrap_or_else(not_found)
        }
        _ => not_found(),
    }
}

fn main() {
    tauri::Builder::default()
        // A second launch (for example "Open with") hands its file to the window that is already open.
        .plugin(tauri_plugin_single_instance::init(|handle, args, folder| {
            if let Some(window) = handle.get_webview_window("main") {
                window.unminimize().ok();
                window.set_focus().ok();
            }
            let files = audio_arguments(&args, Path::new(&folder));
            if files.is_empty() {
                return;
            }
            let app = handle.state::<App>();
            if app.ready.load(Ordering::SeqCst) {
                let songs = app.read_songs(&files.into_iter().collect());
                handle.emit("open-songs", songs).ok();
            } else {
                app.waiting.lock().unwrap().extend(files);
            }
        }))
        .plugin(tauri_plugin_dialog::init())
        .register_asynchronous_uri_scheme_protocol("sonora", |context, request, responder| {
            let handle = context.app_handle().clone();
            std::thread::spawn(move || responder.respond(serve(&handle.state::<App>(), &request)));
        })
        .setup(|app| {
            let paths = app.path();
            let data = match std::env::var_os("SONORA_DATA") {
                Some(folder) => PathBuf::from(folder),
                None => paths.config_dir()?.join("Sonora"),
            };
            let music = paths.audio_dir().unwrap_or_else(|_| data.join("Music"));
            let videos = paths.video_dir().unwrap_or_else(|_| data.join("Videos"));
            let tools_dir = match std::env::var_os("SONORA_TOOLS") {
                Some(folder) => PathBuf::from(folder),
                None => paths.local_data_dir()?.join("Sonora tools"),
            };
            let cache = fs::read(data.join("library-cache-2.json")).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
            let args: Vec<String> = std::env::args().collect();
            let waiting = audio_arguments(&args, &std::env::current_dir().unwrap_or_default());
            app.manage(App {
                data: data.clone(),
                music,
                videos,
                known: Mutex::default(),
                cache: Mutex::new(cache),
                waiting: Mutex::new(waiting),
                ready: AtomicBool::new(false),
                jobs: tools::Jobs::default(),
                tools: tools::Tools { dir: tools_dir },
                streams: Mutex::new(HashMap::new()),
            });
            WebviewWindowBuilder::new(app, "main", WebviewUrl::CustomProtocol("sonora://localhost/index.html".parse()?))
                .title("Sonora")
                .inner_size(1100.0, 760.0)
                .min_inner_size(720.0, 520.0)
                .data_directory(data.join("webview"))
                // Lets a song resume or open without a click first, and keeps timers running when minimised.
                .additional_browser_args("--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection --autoplay-policy=no-user-gesture-required --disable-background-timer-throttling --disable-renderer-backgrounding")
                .build()?;
            Ok(())
        })
        .on_window_event(|window, event| {
            // Give the page a moment to save where it was before closing.
            if let WindowEvent::CloseRequested { api, .. } = event {
                if !window.state::<App>().ready.load(Ordering::SeqCst) {
                    return;
                }
                api.prevent_close();
                window.emit("closing", ()).ok();
                let handle = window.app_handle().clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_secs(3));
                    handle.state::<App>().jobs.cancel_all();
                    handle.exit(0);
                });
            }
        })
        .invoke_handler(tauri::generate_handler![
            load, save, scan, add_paths, ready, pick_folder, pick_files, show_in_folder, open_link, export_backup, import_backup,
            lyrics_load, lyrics_search, lyrics_save, lyrics_import, lyrics_remove, tools_status, tools_install, ytdlp_check,
            ytdlp_update, ffmpeg_check, ffmpeg_update, online_search, online_stream, convert, download, download_cancel, playing, quit
        ])
        .run(tauri::generate_context!())
        .expect("Sonora couldn't start");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn media_ranges() {
        let file = std::env::temp_dir().join("sonora-range.mp3");
        fs::write(&file, b"0123456789").unwrap();
        let body = |range| serve_media(&file, range).unwrap();
        assert_eq!(body(None).body(), b"0123456789");
        assert_eq!(body(Some("bytes=2-4")).body(), b"234");
        assert_eq!(body(Some("bytes=7-")).body(), b"789");
        assert_eq!(body(Some("bytes=-2")).body(), b"89");
        assert_eq!(body(Some("bytes=50-")).status(), 416);
        fs::remove_file(file).unwrap();
    }

    #[test]
    fn only_audio_arguments_are_opened() {
        let dir = std::env::temp_dir().join("sonora-args");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("a.mp3"), b"x").unwrap();
        let args = ["sonora", "--flag", "a.mp3", "missing.mp3", "notes.txt"].map(String::from);
        assert_eq!(audio_arguments(&args, &dir), vec![dir.join("a.mp3")]);
        fs::remove_dir_all(dir).unwrap();
    }
}
