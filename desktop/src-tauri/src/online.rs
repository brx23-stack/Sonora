//! Searching for songs online and streaming them. Uses yt-dlp, the same helper the downloader uses.
//! The audio is passed through Sonora's own address so the equalizer and 8D effects keep working.

use crate::tools::{agent, command, text, Tools};
use serde::Serialize;
use std::io::Read;
use std::process::Stdio;

/// What yt-dlp prints for each hit: id, title, channel and length, separated by tabs.
const TEMPLATE: &str = "%(id)s\t%(title)s\t%(channel,uploader)s\t%(duration)s";
/// The most that is fetched from the internet per request. The player asks for the next part as it plays.
const CHUNK: u64 = 1024 * 1024;

#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct Hit {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub seconds: u64,
}

pub fn valid_id(id: &str) -> bool {
    id.len() == 11 && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

pub fn parse_hits(output: &str) -> Vec<Hit> {
    let mut seen = std::collections::HashSet::new();
    output.lines().filter_map(|line| {
        let parts: Vec<&str> = line.split('\t').collect();
        if parts.len() < 4 || !valid_id(parts[0]) || !seen.insert(parts[0].to_string()) {
            return None;
        }
        let artist = parts[2].trim();
        Some(Hit {
            id: parts[0].to_string(),
            title: Some(parts[1].trim()).filter(|t| !t.is_empty()).unwrap_or("Unknown title").to_string(),
            artist: if artist.is_empty() || artist == "NA" { "Unknown artist".into() } else { artist.to_string() },
            seconds: parts[3].trim().parse::<f64>().map(|d| d as u64).unwrap_or(0),
        })
    }).collect()
}

fn base(tools: &Tools) -> std::process::Command {
    let mut c = command(&tools.ytdlp());
    c.args(["--ignore-config", "--encoding", "utf-8", "--no-warnings", "--socket-timeout", "15"]);
    if tools.deno().is_file() {
        c.arg("--js-runtimes").arg(format!("deno:{}", tools.deno().display()));
    }
    c
}

fn run(mut c: std::process::Command) -> Result<String, String> {
    let out = c.stdin(Stdio::null()).output().map_err(text)?;
    if out.status.success() {
        Ok(String::from_utf8_lossy(&out.stdout).into_owned())
    } else {
        Err(crate::tools::explain(&String::from_utf8_lossy(&out.stderr)))
    }
}

pub fn search(tools: &Tools, query: &str) -> Result<Vec<Hit>, String> {
    let query = query.split_whitespace().collect::<Vec<_>>().join(" ");
    if query.is_empty() {
        return Ok(Vec::new());
    }
    let mut c = base(tools);
    c.args(["--flat-playlist", "--print", TEMPLATE]).arg(format!("ytsearch20:{query}"));
    run(c).map(|out| parse_hits(&out))
}

/// The address the audio itself can be fetched from. It stops working after a few hours.
pub fn stream_address(tools: &Tools, id: &str) -> Result<String, String> {
    if !valid_id(id) {
        return Err("That isn't a song".into());
    }
    let mut c = base(tools);
    c.args(["--no-playlist", "-f", "bestaudio[ext=m4a]/bestaudio/best", "-g", "--"])
        .arg(format!("https://www.youtube.com/watch?v={id}"));
    run(c)?.lines().map(str::trim).find(|l| l.starts_with("https://")).map(str::to_string)
        .ok_or_else(|| "Couldn't find a stream for this one".into())
}

/// "bytes=5-" -> (5, None); "bytes=5-9" -> (5, Some(9)); anything else -> from the start.
pub fn parse_range(range: Option<&str>) -> (u64, Option<u64>) {
    range.and_then(|r| r.strip_prefix("bytes=")).and_then(|r| r.split_once('-'))
        .map(|(from, to)| (from.parse().unwrap_or(0), to.parse().ok())).unwrap_or((0, None))
}

pub struct Part {
    pub kind: String,
    pub range: String,
    pub body: Vec<u8>,
}

/// One piece of the song, fetched with a normal range request.
pub fn fetch_part(url: &str, range: Option<&str>) -> Option<Part> {
    let (from, to) = parse_range(range);
    let end = to.map_or(from + CHUNK - 1, |t| t.min(from + CHUNK - 1));
    let response = agent().get(url).set("Range", &format!("bytes={from}-{end}")).call().ok()?;
    let kind = response.header("content-type").unwrap_or("audio/mp4").to_string();
    let partial = response.status() == 206;
    let upstream = response.header("content-range").map(str::to_string);
    let mut body = Vec::new();
    // A server that ignores the range sends the whole song: keep only the part that was asked for.
    response.into_reader().take(if partial { CHUNK } else { u64::MAX }).read_to_end(&mut body).ok()?;
    if partial {
        return Some(Part { kind, range: upstream?, body });
    }
    let total = body.len() as u64;
    if from >= total {
        return None;
    }
    let stop = (end + 1).min(total);
    let body = body[from as usize..stop as usize].to_vec();
    Some(Part { kind, range: format!("bytes {from}-{}/{total}", stop - 1), body })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn search_results_are_read() {
        let out = "dQw4w9WgXcQ\tNever Gonna Give You Up\tRick Astley\t213.0\nbad\tx\ty\t1\nabcdefghijk\tTitle\tNA\tNA\ndQw4w9WgXcQ\tdup\ta\t1\n";
        let hits = parse_hits(out);
        assert_eq!(hits.len(), 2);
        assert_eq!(hits[0], Hit { id: "dQw4w9WgXcQ".into(), title: "Never Gonna Give You Up".into(), artist: "Rick Astley".into(), seconds: 213 });
        assert_eq!(hits[1].artist, "Unknown artist");
        assert_eq!(hits[1].seconds, 0);
    }

    #[test]
    fn only_real_ids_are_accepted() {
        assert!(valid_id("dQw4w9WgXcQ"));
        assert!(!valid_id("dQw4w9WgXc"));
        assert!(!valid_id("dQw4w9WgX;Q"));
        assert!(!valid_id("../../etc/p"));
    }

    #[test]
    fn ranges_are_read() {
        assert_eq!(parse_range(Some("bytes=5-")), (5, None));
        assert_eq!(parse_range(Some("bytes=5-9")), (5, Some(9)));
        assert_eq!(parse_range(None), (0, None));
        assert_eq!(parse_range(Some("items=1-2")), (0, None));
    }
}
