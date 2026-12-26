//! The link downloader and the helper programs it (and the MP3 converter) needs.
//! Nothing here is downloaded until the user agrees to it in the window.

use serde::Serialize;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::Mutex;
use std::time::Duration;

const YTDLP_RELEASES: &str = "https://github.com/yt-dlp/yt-dlp/releases";
const FFMPEG_RELEASE: &str = "https://github.com/yt-dlp/FFmpeg-Builds/releases/download/latest";
const FFMPEG_ZIP: &str = "ffmpeg-master-latest-win64-gpl-shared.zip";
const DENO_RELEASE: &str = "https://github.com/denoland/deno/releases/latest/download";
const DENO_ZIP: &str = "deno-x86_64-pc-windows-msvc.zip";

fn exe(name: &str) -> String {
    if cfg!(windows) { format!("{name}.exe") } else { name.to_string() }
}

/// A command that never flashes a console window.
pub(crate) fn command(program: &Path) -> Command {
    #[allow(unused_mut)]
    let mut c = Command::new(program);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        c.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        c.process_group(0);
    }
    c
}

#[derive(Clone)]
pub struct Tools {
    pub dir: PathBuf,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Status {
    pub converter: bool,
    pub downloader: bool,
    pub version: Option<String>,
}

impl Tools {
    pub fn ytdlp(&self) -> PathBuf { self.dir.join(exe("yt-dlp")) }
    pub fn ffmpeg(&self) -> PathBuf { self.dir.join("ffmpeg").join(exe("ffmpeg")) }
    pub fn ffprobe(&self) -> PathBuf { self.dir.join("ffmpeg").join(exe("ffprobe")) }
    pub fn deno(&self) -> PathBuf { self.dir.join(exe("deno")) }

    pub fn has_converter(&self) -> bool { self.ffmpeg().is_file() && self.ffprobe().is_file() }
    pub fn has_downloader(&self) -> bool { self.has_converter() && self.ytdlp().is_file() && self.deno().is_file() }

    pub fn version(&self) -> Option<String> {
        let out = command(&self.ytdlp()).arg("--version").output().ok()?;
        out.status.success().then(|| String::from_utf8_lossy(&out.stdout).trim().to_string())
    }

    pub fn status(&self) -> Status {
        Status { converter: self.has_converter(), downloader: self.has_downloader(), version: self.version() }
    }

    /// Fetches whatever is missing. `progress` gets a short description and 0–100.
    pub fn install(&self, downloader: bool, progress: &dyn Fn(&str, u32)) -> Result<(), String> {
        if !cfg!(windows) {
            return Err("Automatic setup is only available on Windows".into());
        }
        fs::create_dir_all(&self.dir).map_err(text)?;
        if !self.has_converter() {
            self.install_ffmpeg(progress)?;
        }
        if downloader && !self.deno().is_file() {
            // Published as the output of PowerShell's Get-FileHash: "Hash : ABC…".
            let sums = fetch_text(&format!("{DENO_RELEASE}/{DENO_ZIP}.sha256sum"))?;
            let hash = sums.split_whitespace().find(|w| w.len() == 64 && w.chars().all(|c| c.is_ascii_hexdigit()))
                .ok_or("Couldn't read the checksum")?.to_ascii_lowercase();
            let zip = self.dir.join("deno.zip");
            fetch(&format!("{DENO_RELEASE}/{DENO_ZIP}"), &zip, &hash, &|p| progress("JavaScript engine", p))?;
            unzip(&zip, &self.dir, |name| (name == "deno.exe").then(|| name.to_string()))?;
            fs::remove_file(zip).ok();
        }
        if downloader && !self.ytdlp().is_file() {
            self.update(progress)?;
        }
        Ok(())
    }

    fn ffmpeg_marker(&self) -> PathBuf { self.dir.join("ffmpeg").join(".sha256") }

    /// True when the FFmpeg build on GitHub differs from the one installed here.
    pub fn ffmpeg_outdated(&self) -> Result<bool, String> {
        if !self.has_converter() {
            return Ok(false);
        }
        let sums = fetch_text(&format!("{FFMPEG_RELEASE}/checksums.sha256"))?;
        let latest = checksum(&sums, FFMPEG_ZIP)?;
        Ok(fs::read_to_string(self.ffmpeg_marker()).map(|s| s.trim() != latest).unwrap_or(true))
    }

    /// Downloads FFmpeg (checked against its published checksum) and swaps it in for any older copy.
    pub fn install_ffmpeg(&self, progress: &dyn Fn(&str, u32)) -> Result<(), String> {
        fs::create_dir_all(&self.dir).map_err(text)?;
        let sums = fetch_text(&format!("{FFMPEG_RELEASE}/checksums.sha256"))?;
        let hash = checksum(&sums, FFMPEG_ZIP)?;
        let zip = self.dir.join("ffmpeg.zip");
        fetch(&format!("{FFMPEG_RELEASE}/{FFMPEG_ZIP}"), &zip, &hash, &|p| progress("FFmpeg", p))?;
        // Unpack beside the old copy first so a failed update never leaves the app without FFmpeg.
        let fresh = self.dir.join("ffmpeg.new");
        fs::remove_dir_all(&fresh).ok();
        // The programs and their libraries all sit in the zip's bin folder.
        let unpacked = unzip(&zip, &fresh, |name| name.split_once("/bin/").map(|(_, file)| file.to_string()));
        fs::remove_file(&zip).ok();
        unpacked?;
        fs::write(fresh.join(".sha256"), &hash).map_err(text)?;
        let current = self.dir.join("ffmpeg");
        let old = self.dir.join("ffmpeg.old");
        fs::remove_dir_all(&old).ok();
        if current.exists() {
            fs::rename(&current, &old)
                .map_err(|_| "FFmpeg is in use. Wait for downloads and conversions to finish, then try again.".to_string())?;
        }
        if let Err(e) = fs::rename(&fresh, &current) {
            fs::rename(&old, &current).ok();
            return Err(text(e));
        }
        fs::remove_dir_all(&old).ok();
        Ok(())
    }

    /// Replaces yt-dlp with the newest release.
    pub fn update(&self, progress: &dyn Fn(&str, u32)) -> Result<(), String> {
        fs::create_dir_all(&self.dir).map_err(text)?;
        let file = if cfg!(windows) { "yt-dlp.exe" } else { "yt-dlp" };
        let tag = latest_version()?;
        let base = format!("{YTDLP_RELEASES}/download/{tag}");
        let sums = fetch_text(&format!("{base}/SHA2-256SUMS"))?;
        let fresh = self.dir.join("yt-dlp.new");
        fetch(&format!("{base}/{file}"), &fresh, &checksum(&sums, file)?, &|p| progress("yt-dlp", p))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&fresh, fs::Permissions::from_mode(0o755)).map_err(text)?;
        }
        fs::rename(&fresh, self.ytdlp()).map_err(|_| "yt-dlp is in use. Wait for downloads to finish, then try again.".to_string())
    }
}

pub(crate) fn text<E: std::fmt::Display>(e: E) -> String { e.to_string() }

pub(crate) fn agent() -> ureq::Agent {
    ureq::AgentBuilder::new().timeout_connect(Duration::from_secs(20)).timeout_read(Duration::from_secs(60))
        .user_agent("Sonora desktop music player").build()
}

/// The tag of the newest yt-dlp release, taken from where "latest" redirects to.
pub fn latest_version() -> Result<String, String> {
    let response = ureq::AgentBuilder::new().redirects(0).timeout(Duration::from_secs(20)).build()
        .get(&format!("{YTDLP_RELEASES}/latest")).call().map_err(text)?;
    let tag = response.header("location").and_then(|l| l.rsplit('/').next()).unwrap_or_default();
    if !tag.is_empty() && tag.chars().all(|c| c.is_ascii_digit() || c == '.') {
        Ok(tag.to_string())
    } else {
        Err("Couldn't check for a new version".into())
    }
}

fn fetch_text(url: &str) -> Result<String, String> {
    agent().get(url).call().map_err(text)?.into_string().map_err(text)
}

fn checksum(list: &str, file: &str) -> Result<String, String> {
    list.lines()
        .filter_map(|line| line.split_once(char::is_whitespace))
        .find(|(_, name)| name.trim().trim_start_matches('*') == file)
        .map(|(hash, _)| hash.to_ascii_lowercase())
        .ok_or_else(|| format!("No checksum published for {file}"))
}

/// Downloads to `target` and only keeps the file if it matches the published checksum.
fn fetch(url: &str, target: &Path, sha256: &str, progress: &dyn Fn(u32)) -> Result<(), String> {
    let response = agent().get(url).call().map_err(text)?;
    let total: u64 = response.header("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
    let mut reader = response.into_reader();
    let part = target.with_extension("part");
    let mut file = fs::File::create(&part).map_err(text)?;
    let mut hash = Sha256::new();
    let mut buffer = vec![0u8; 128 * 1024];
    let (mut done, mut last) = (0u64, u32::MAX);
    loop {
        let n = reader.read(&mut buffer).map_err(text)?;
        if n == 0 { break; }
        file.write_all(&buffer[..n]).map_err(text)?;
        hash.update(&buffer[..n]);
        done += n as u64;
        let percent = if total > 0 { (done * 100 / total) as u32 } else { 0 };
        if percent != last { last = percent; progress(percent); }
    }
    drop(file);
    let actual: String = hash.finalize().iter().map(|b| format!("{b:02x}")).collect();
    if actual != sha256 {
        fs::remove_file(&part).ok();
        return Err("The download was damaged. Please try again.".into());
    }
    fs::rename(&part, target).map_err(text)
}

fn unzip(zip: &Path, into: &Path, pick: impl Fn(&str) -> Option<String>) -> Result<(), String> {
    fs::create_dir_all(into).map_err(text)?;
    let mut archive = zip::ZipArchive::new(fs::File::open(zip).map_err(text)?).map_err(text)?;
    for i in 0..archive.len() {
        let mut entry = archive.by_index(i).map_err(text)?;
        let Some(name) = pick(entry.name()) else { continue };
        // Only plain file names: nothing may be written outside the folder.
        if entry.is_dir() || name.is_empty() || name.contains(['/', '\\']) || name.starts_with('.') { continue; }
        let mut out = fs::File::create(into.join(name)).map_err(text)?;
        std::io::copy(&mut entry, &mut out).map_err(text)?;
    }
    Ok(())
}

// ---- Converting ----

pub fn convert(tools: &Tools, source: &Path, folder: &Path, bitrate: u32) -> Option<PathBuf> {
    fs::create_dir_all(folder).ok()?;
    let base = source.file_stem()?.to_string_lossy().into_owned();
    let mut target = folder.join(format!("{base}.mp3"));
    for i in 2.. {
        if !target.exists() { break; }
        target = folder.join(format!("{base} ({i}).mp3"));
    }
    let rate = if [128, 192, 256, 320].contains(&bitrate) { bitrate } else { 192 };
    let ok = command(&tools.ffmpeg())
        .args(["-nostdin", "-n", "-i"]).arg(source)
        .args(["-vn", "-codec:a", "libmp3lame", "-b:a", &format!("{rate}k"), "-map_metadata", "0"]).arg(&target)
        .stdout(Stdio::null()).stderr(Stdio::null()).status().map(|s| s.success()).unwrap_or(false);
    if ok { Some(target) } else { fs::remove_file(&target).ok(); None }
}

// ---- Downloading from a link ----

#[derive(Serialize, Clone, Default)]
pub struct Progress {
    pub id: u32,
    pub state: &'static str,
    pub percent: f32,
    pub speed: String,
    /// Bytes saved so far and the size of the part being fetched (0 when unknown).
    pub downloaded: u64,
    pub total: u64,
    pub files: Vec<String>,
    pub message: String,
}

pub struct Request {
    pub id: u32,
    pub url: String,
    /// "audio" or "video".
    pub kind: String,
    /// Largest video height, or 0 for the best there is.
    pub height: u32,
    pub playlist: bool,
}

#[derive(Default)]
pub struct Jobs(Mutex<HashMap<u32, Option<u32>>>);

impl Jobs {
    pub fn cancel(&self, id: u32) {
        if let Some(pid) = self.0.lock().unwrap().remove(&id).flatten() {
            #[cfg(windows)]
            command(Path::new("taskkill")).args(["/T", "/F", "/PID", &pid.to_string()]).status().ok();
            #[cfg(unix)]
            Command::new("kill").args(["-9", &format!("-{pid}")]).status().ok();
        }
    }

    pub fn cancel_all(&self) {
        let ids: Vec<u32> = self.0.lock().unwrap().keys().copied().collect();
        ids.into_iter().for_each(|id| self.cancel(id));
    }
}

pub fn valid_url(url: &str) -> bool {
    (url.starts_with("https://") || url.starts_with("http://")) && !url.chars().any(|c| c.is_whitespace() || c.is_control())
}

pub fn arguments(tools: &Tools, request: &Request, folder: &Path) -> Vec<String> {
    let mut args: Vec<String> = [
        "--ignore-config", "--encoding", "utf-8", "--newline", "--progress",
        "--progress-template", "download:SONORA|%(progress._percent_str)s|%(progress._speed_str)s|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s",
        "--print", "after_move:SONORAFILE|%(filepath)s",
        // An incomplete download is a failure, not a short file.
        "--abort-on-unavailable-fragments",
        // Switching between Wi-Fi and mobile data breaks the connection for a moment: wait and carry on
        // from the part file instead of giving up.
        "--retries", "30", "--fragment-retries", "30", "--socket-timeout", "20",
        "--retry-sleep", "http:exp=1:30", "--retry-sleep", "fragment:exp=1:30", "--continue",
        "--windows-filenames", "--no-overwrites", "--embed-metadata",
    ].iter().map(|s| s.to_string()).collect();
    args.push("--ffmpeg-location".into());
    args.push(tools.ffmpeg().parent().unwrap_or(Path::new("")).to_string_lossy().into_owned());
    if tools.deno().is_file() {
        args.push("--js-runtimes".into());
        args.push(format!("deno:{}", tools.deno().display()));
    }
    args.push(if request.playlist { "--yes-playlist" } else { "--no-playlist" }.into());
    let mut add = |list: &[&str]| args.extend(list.iter().map(|s| s.to_string()));
    if request.kind == "video" {
        let limit = if request.height > 0 { format!("[height<={}]", request.height) } else { String::new() };
        add(&["-f", &format!("bv*{limit}+ba/b{limit}/bv*+ba/b"), "-S", "vcodec:h264,res,acodec:m4a", "--merge-output-format", "mp4", "--remux-video", "mp4"]);
    } else {
        add(&["-f", "ba/b", "-x", "--audio-format", "mp3", "--audio-quality", "0", "--embed-thumbnail"]);
    }
    args.push("-o".into());
    args.push(folder.join("%(title).150B [%(id)s].%(ext)s").to_string_lossy().into_owned());
    args.push("--".into());
    args.push(request.url.clone());
    args
}

/// True when the file really contains something playable, so a 0-second download is never reported as done.
pub fn playable(tools: &Tools, file: &Path) -> bool {
    if fs::metadata(file).map(|m| m.len() == 0).unwrap_or(true) { return false; }
    let out = command(&tools.ffprobe())
        .args(["-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0"]).arg(file)
        .stderr(Stdio::null()).output();
    match out {
        Ok(out) if out.status.success() => String::from_utf8_lossy(&out.stdout).trim().parse::<f64>().map(|d| d > 0.0).unwrap_or(false),
        _ => false,
    }
}

/// yt-dlp's error lines, shortened to something that can be shown.
pub fn explain(errors: &str) -> String {
    let line = errors.lines().rev().find(|l| l.starts_with("ERROR:")).unwrap_or("");
    if errors.contains("DRM") {
        "This is protected (DRM) and can't be downloaded.".into()
    } else if line.contains("Unsupported URL") {
        "That site or link isn't supported.".into()
    } else if line.is_empty() {
        "The download failed. Try again, or update yt-dlp.".into()
    } else {
        line.trim_start_matches("ERROR:").trim().chars().take(240).collect()
    }
}

pub fn download(tools: &Tools, jobs: &Jobs, request: Request, folder: &Path, report: &dyn Fn(Progress)) {
    let id = request.id;
    let mut state = Progress { id, state: "running", ..Default::default() };
    let fail = |state: &mut Progress, message: String| {
        state.state = "failed";
        state.message = message;
        report(state.clone());
    };
    if !valid_url(&request.url) { return fail(&mut state, "Paste a link that starts with http:// or https://".into()); }
    if let Err(e) = fs::create_dir_all(folder) { return fail(&mut state, e.to_string()); }
    jobs.0.lock().unwrap().insert(id, None);
    report(state.clone());

    let child = command(&tools.ytdlp())
        .args(arguments(tools, &request, folder))
        .env("PYTHONIOENCODING", "utf-8")
        .stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped())
        .spawn();
    let mut child = match child {
        Ok(child) => child,
        Err(e) => { jobs.0.lock().unwrap().remove(&id); return fail(&mut state, e.to_string()); }
    };
    jobs.0.lock().unwrap().insert(id, Some(child.id()));

    let mut stderr = child.stderr.take().unwrap();
    let errors = std::thread::spawn(move || {
        let mut all = Vec::new();
        stderr.read_to_end(&mut all).ok();
        String::from_utf8_lossy(&all).into_owned()
    });
    let mut files = Vec::new();
    let mut reader = BufReader::new(child.stdout.take().unwrap());
    let mut bytes = Vec::new();
    while matches!(reader.read_until(b'\n', &mut bytes), Ok(n) if n > 0) {
        let line = String::from_utf8_lossy(&bytes).trim().to_string();
        bytes.clear();
        if let Some(path) = line.strip_prefix("SONORAFILE|") {
            files.push(PathBuf::from(path));
        } else if let Some(rest) = line.strip_prefix("SONORA|") {
            let mut parts = rest.split('|');
            if let Some(Ok(percent)) = parts.next().map(|p| p.trim().trim_end_matches('%').parse::<f32>()) {
                state.percent = percent;
                state.speed = parts.next().unwrap_or("").trim().to_string();
                let mut bytes = || parts.next().and_then(|v| v.trim().parse::<f64>().ok()).filter(|v| *v > 0.0).unwrap_or(0.0) as u64;
                state.downloaded = bytes();
                let (exact, estimate) = (bytes(), bytes());
                state.total = if exact > 0 { exact } else { estimate };
                report(state.clone());
            }
        }
    }
    let success = child.wait().map(|s| s.success()).unwrap_or(false);
    let errors = errors.join().unwrap_or_default();
    if jobs.0.lock().unwrap().remove(&id).is_none() {
        state.state = "cancelled";
        return report(state);
    }

    let mut broken = 0;
    files.retain(|file| {
        let ok = playable(tools, file);
        if !ok { broken += 1; fs::remove_file(file).ok(); }
        ok
    });
    state.files = files.iter().map(|f| f.to_string_lossy().into_owned()).collect();
    if state.files.is_empty() {
        let message = if broken > 0 { "The file came out empty (0 seconds), so it was removed. Try again.".into() } else { explain(&errors) };
        return fail(&mut state, message);
    }
    state.state = "done";
    state.percent = 100.0;
    if broken > 0 || !success { state.message = "Some items failed. Retry to get the rest.".into(); }
    report(state);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn request(kind: &str, height: u32) -> Request {
        Request { id: 1, url: "https://example.com/v".into(), kind: kind.into(), height, playlist: false }
    }

    #[test]
    fn only_web_links_are_accepted() {
        assert!(valid_url("https://example.com/a?b=c"));
        for bad in ["file:///etc/passwd", "--exec=calc", "https://a b", ""] {
            assert!(!valid_url(bad), "{bad}");
        }
    }

    #[test]
    fn the_link_can_never_be_read_as_an_option() {
        let args = arguments(&Tools { dir: "/t".into() }, &request("audio", 0), Path::new("/m"));
        assert_eq!(args[args.len() - 2], "--");
        assert!(args.contains(&"mp3".to_string()));
        let video = arguments(&Tools { dir: "/t".into() }, &request("video", 720), Path::new("/m"));
        assert!(video.iter().any(|a| a.contains("[height<=720]")));
    }

    #[test]
    fn checksums_are_matched_by_exact_name() {
        let list = "AA  yt-dlp.exe\nbb *yt-dlp\n";
        assert_eq!(checksum(list, "yt-dlp").unwrap(), "bb");
        assert_eq!(checksum(list, "yt-dlp.exe").unwrap(), "aa");
        assert!(checksum(list, "other").is_err());
    }

    #[test]
    fn errors_are_readable() {
        assert_eq!(explain("ERROR: Unsupported URL: x"), "That site or link isn't supported.");
        assert_eq!(explain("WARNING: y\nERROR: Video unavailable"), "Video unavailable");
    }
}
