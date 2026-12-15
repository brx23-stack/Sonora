//! Finding songs on disk and reading their tags.

use lofty::config::ParseOptions;
use lofty::file::{AudioFile, TaggedFileExt};
use lofty::picture::PictureType;
use lofty::probe::Probe;
use lofty::tag::{Accessor, ItemKey};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

pub const EXTENSIONS: [&str; 7] = ["mp3", "m4a", "aac", "flac", "wav", "ogg", "opus"];

pub fn mime(path: &Path) -> Option<&'static str> {
    let ext = path.extension()?.to_str()?.to_ascii_lowercase();
    Some(match ext.as_str() {
        "mp3" => "audio/mpeg",
        "m4a" => "audio/mp4",
        "aac" => "audio/aac",
        "flac" => "audio/flac",
        "wav" => "audio/wav",
        "ogg" | "opus" => "audio/ogg",
        _ => return None,
    })
}

pub fn is_audio(path: &Path) -> bool {
    mime(path).is_some()
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Song {
    pub path: String,
    pub mtime: u64,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub album_artist: String,
    pub track: u32,
    pub disc: u32,
    pub duration: f64,
    pub gain: Option<f64>,
}

fn walk(folder: &Path, out: &mut BTreeSet<PathBuf>, depth: u32) {
    let Ok(entries) = fs::read_dir(folder) else { return };
    for entry in entries.flatten() {
        let Ok(kind) = entry.file_type() else { continue };
        let path = entry.path();
        if kind.is_dir() {
            if depth < 12 && !entry.file_name().to_string_lossy().starts_with('.') {
                walk(&path, out, depth + 1);
            }
        } else if kind.is_file() && is_audio(&path) {
            out.insert(path);
        }
    }
}

pub fn find(folders: &[String], files: &[String]) -> BTreeSet<PathBuf> {
    let mut found = BTreeSet::new();
    for folder in folders {
        walk(Path::new(folder), &mut found, 0);
    }
    found.extend(files.iter().map(PathBuf::from).filter(|p| is_audio(p)));
    found
}

fn parse_gain(text: &str) -> Option<f64> {
    let t = text.trim();
    let t = t.strip_suffix("dB").or_else(|| t.strip_suffix("DB")).or_else(|| t.strip_suffix("db")).unwrap_or(t);
    t.trim().parse::<f64>().ok().filter(|v| v.is_finite())
}

/// Opus files store their gain as R128 (Q7.8, relative to -23 LUFS).
fn r128_gain(path: &Path) -> Option<f64> {
    if !path.extension()?.eq_ignore_ascii_case("opus") {
        return None;
    }
    let mut file = fs::File::open(path).ok()?;
    let opus = lofty::ogg::OpusFile::read_from(&mut file, ParseOptions::new().read_cover_art(false)).ok()?;
    let value: f64 = opus.vorbis_comments().get("R128_TRACK_GAIN")?.trim().parse().ok()?;
    Some(value / 256.0 + 5.0)
}

fn read_song(path: &Path, mtime: u64) -> Song {
    let stem = path.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let mut song = Song {
        path: path.to_string_lossy().into_owned(),
        mtime,
        title: stem,
        artist: "Unknown artist".into(),
        album: "Unknown album".into(),
        album_artist: String::new(),
        track: 0,
        disc: 0,
        duration: 0.0,
        gain: None,
    };
    // Unreadable tags: still list the file under its name.
    let options = ParseOptions::new().read_cover_art(false);
    let Ok(file) = Probe::open(path).and_then(|p| p.options(options).guess_file_type().map_err(Into::into)).and_then(|p| p.read()) else {
        return song;
    };
    song.duration = file.properties().duration().as_secs_f64();
    if let Some(tag) = file.primary_tag().or_else(|| file.first_tag()) {
        let text = |v: Option<std::borrow::Cow<'_, str>>| v.map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
        if let Some(v) = text(tag.title()) { song.title = v; }
        if let Some(v) = text(tag.artist()) { song.artist = v; }
        if let Some(v) = text(tag.album()) { song.album = v; }
        song.album_artist = tag.get_string(&ItemKey::AlbumArtist).unwrap_or_default().to_string();
        song.track = tag.track().unwrap_or(0);
        song.disc = tag.disk().unwrap_or(0);
        song.gain = tag.get_string(&ItemKey::ReplayGainTrackGain).and_then(parse_gain);
    }
    if song.gain.is_none() {
        song.gain = r128_gain(path);
    }
    song
}

/// Reads the songs, reusing what is in the cache for files that haven't changed.
pub fn read(files: &BTreeSet<PathBuf>, cache: &mut HashMap<String, Song>) -> Vec<Song> {
    let list: Vec<&PathBuf> = files.iter().collect();
    let workers = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).min(6);
    let shared: &HashMap<String, Song> = cache;
    let songs: Vec<Song> = std::thread::scope(|scope| {
        let handles: Vec<_> = list
            .chunks(list.len().div_ceil(workers).max(1))
            .map(|chunk| {
                scope.spawn(move || {
                    chunk
                        .iter()
                        .filter_map(|path| {
                            let meta = fs::metadata(path).ok()?;
                            let mtime = meta.modified().ok()?.duration_since(UNIX_EPOCH).ok()?.as_millis() as u64;
                            match shared.get(path.to_string_lossy().as_ref()) {
                                Some(song) if song.mtime == mtime => Some(song.clone()),
                                _ => Some(read_song(path, mtime)),
                            }
                        })
                        .collect::<Vec<_>>()
                })
            })
            .collect();
        handles.into_iter().flat_map(|h| h.join().unwrap_or_default()).collect()
    });
    for song in &songs {
        cache.insert(song.path.clone(), song.clone());
    }
    songs
}

/// The front cover stored in the file, with its type.
pub fn cover(path: &Path) -> Option<(Vec<u8>, String)> {
    let file = lofty::read_from_path(path).ok()?;
    let pictures: Vec<_> = file.tags().iter().flat_map(|t| t.pictures()).collect();
    let picture = pictures.iter().find(|p| p.pic_type() == PictureType::CoverFront).or_else(|| pictures.first())?;
    let kind = picture.mime_type().map(|m| m.as_str().to_string()).unwrap_or_else(|| "image/jpeg".into());
    Some((picture.data().to_vec(), kind))
}

/// Length of a media file in seconds, if it can be read.
#[cfg(test)]
pub fn duration(path: &Path) -> f64 {
    lofty::read_from_path(path).map(|f| f.properties().duration().as_secs_f64()).unwrap_or(0.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn replay_gain_text() {
        assert_eq!(parse_gain("-6.50 dB"), Some(-6.5));
        assert_eq!(parse_gain("+2.1"), Some(2.1));
        assert_eq!(parse_gain("loud"), None);
    }

    #[test]
    fn a_damaged_file_is_still_listed() {
        let dir = std::env::temp_dir().join("sonora-test-lib");
        fs::create_dir_all(dir.join(".hidden")).unwrap();
        fs::write(dir.join("broken.mp3"), b"not audio").unwrap();
        fs::write(dir.join("notes.txt"), b"x").unwrap();
        fs::write(dir.join(".hidden/secret.mp3"), b"x").unwrap();
        let found = find(&[dir.to_string_lossy().into_owned()], &[]);
        assert_eq!(found.len(), 1);
        let songs = read(&found, &mut HashMap::new());
        assert_eq!(songs[0].title, "broken");
        assert_eq!(duration(&dir.join("broken.mp3")), 0.0);
        fs::remove_dir_all(dir).unwrap();
    }
}
