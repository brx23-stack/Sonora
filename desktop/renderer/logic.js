// Pure logic shared by the window, the main process and the tests.
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.Logic = factory();
})(typeof self !== 'undefined' ? self : this, function () {
  const lower = (s) => String(s || '').toLowerCase();
  const byName = (a, b) => String(a).localeCompare(String(b), undefined, { sensitivity: 'base', numeric: true });

  function baseName(p) { return String(p).split(/[\\/]/).pop(); }
  function dirName(p) { const i = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\')); return i < 0 ? '' : p.slice(0, i); }

  function formatTime(seconds) {
    const s = Math.max(0, Math.floor(seconds || 0));
    return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
  }

  function groupSongs(songs, kind) {
    const map = new Map();
    for (const s of songs) {
      const key = kind === 'album' ? lower(s.album) + '\u0000' + lower(s.albumArtist || dirName(s.path))
        : kind === 'artist' ? lower(s.artist) : dirName(s.path);
      if (!map.has(key)) map.set(key, []);
      map.get(key).push(s);
    }
    return [...map.entries()].map(([key, members]) => {
      const count = members.length === 1 ? '1 song' : `${members.length} songs`;
      const first = members[0];
      let name, detail, list = members;
      if (kind === 'album') {
        const artists = new Set(members.map((m) => m.artist));
        name = first.album;
        detail = `${artists.size === 1 ? first.artist : 'Various artists'} • ${count}`;
        const order = (m) => (m.track ? (m.disc || 1) * 1000 + m.track : Infinity);
        list = [...members].sort((a, b) => (order(a) === order(b) ? 0 : order(a) - order(b)));
      } else if (kind === 'artist') {
        name = first.artist; detail = count;
      } else {
        name = baseName(key) || key; detail = `${count} • ${key}`;
      }
      return { key, name, detail, ids: list.map((m) => m.path) };
    }).sort((a, b) => byName(a.name, b.name));
  }

  // ---- ReplayGain: songs are only ever turned down, as on Android ----
  function replayVolume(db) {
    if (typeof db !== 'number' || !isFinite(db)) return 1;
    return Math.min(1, Math.max(0.05, Math.pow(10, db / 20)));
  }

  // ---- Lyrics ----
  function parseLrc(text) {
    const lines = [];
    for (const raw of String(text).split(/\r?\n/)) {
      const stamps = [...raw.matchAll(/\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]/g)];
      if (!stamps.length) continue;
      const words = raw.replace(/\[[^\]]*\]/g, '').trim();
      for (const m of stamps) {
        const fraction = m[3] ? Number(m[3]) / Math.pow(10, m[3].length) : 0;
        lines.push({ time: Number(m[1]) * 60 + Number(m[2]) + fraction, text: words });
      }
    }
    return lines.sort((a, b) => a.time - b.time);
  }

  function lyricsQuery(title) {
    return String(title).replace(/\[[^\]]*\]/g, ' ').replace(/\([^)]*\)/g, ' ')
      .replace(/\.(mp3|m4a|opus|ogg|flac|wav|aac)$/i, ' ').replace(/\s+/g, ' ').trim();
  }

  function pickLyrics(results, song) {
    let best = null, bestScore = Infinity;
    for (const item of results) {
      if (!item || item.instrumental) continue;
      if (!item.syncedLyrics && !item.plainLyrics) continue;
      const diff = song.duration > 0 && item.duration != null ? Math.abs(item.duration - song.duration) : 0;
      if (song.duration > 0 && diff > 8) continue;
      const artist = lower(item.artistName);
      const artistMatch = artist && (lower(song.title).includes(artist) || lower(song.artist).includes(artist));
      const score = diff - (artistMatch ? 3 : 0) - (item.syncedLyrics ? 1 : 0);
      if (score < bestScore) { best = item; bestScore = score; }
    }
    return best;
  }

  // ---- Backup, in the same format as the Android app ----
  function backupId(path, taken) {
    let h = 2166136261;
    for (let i = 0; i < path.length; i++) h = Math.imul(h ^ path.charCodeAt(i), 16777619) >>> 0;
    let id = h + 1;
    while (taken.has(id)) id++;
    taken.add(id);
    return id;
  }

  function makeBackup(data, songs) {
    const used = new Set([...data.favourites, ...Object.keys(data.playCounts), ...data.playlists.flatMap((p) => p.songs)]);
    const ids = new Map(), taken = new Set(), saved = {};
    for (const s of songs) {
      if (!used.has(s.path)) continue;
      const id = backupId(s.path, taken);
      ids.set(s.path, id);
      saved[id] = { file: baseName(s.path), title: s.title, artist: s.artist, durationMs: Math.round(s.duration * 1000) };
    }
    const tr = (list) => list.map((p) => ids.get(p)).filter((x) => x !== undefined);
    const trObject = (o) => Object.fromEntries(Object.entries(o || {}).filter(([p]) => ids.has(p)).map(([p, v]) => [ids.get(p), v]));
    return {
      app: 'sonora', version: 1, songs: saved,
      favourites: tr(data.favourites),
      playlists: data.playlists.map((p) => ({ name: p.name, songs: tr(p.songs), added: trObject(p.added), sort: p.sort, created: p.created })),
      playCounts: trObject(data.playCounts),
    };
  }

  function matchSong(saved, byFile, byTags) {
    const close = (list) => (list || [])
      .map((s) => ({ s, diff: Math.abs(s.duration * 1000 - saved.durationMs) }))
      .filter((x) => x.diff <= 2000).sort((a, b) => a.diff - b.diff)[0]?.s.path;
    return close(byFile.get(lower(saved.file))) || close(byTags.get(lower(saved.title) + '\u0000' + lower(saved.artist)));
  }

  // Adds a backup to data; nothing is removed. Throws if it isn't a Sonora backup.
  function restoreBackup(data, songs, backup) {
    if (!backup || backup.app !== 'sonora' || !backup.songs || !Array.isArray(backup.playlists)) throw new Error('Not a Sonora backup');
    const byFile = new Map(), byTags = new Map();
    const push = (m, k, v) => (m.has(k) ? m.get(k).push(v) : m.set(k, [v]));
    for (const s of songs) {
      push(byFile, lower(baseName(s.path)), s);
      push(byTags, lower(s.title) + '\u0000' + lower(s.artist), s);
    }
    const ids = new Map();
    let missing = 0;
    for (const [id, saved] of Object.entries(backup.songs)) {
      const match = matchSong(saved, byFile, byTags);
      if (match) ids.set(String(id), match); else missing++;
    }
    const tr = (list) => (list || []).map((id) => ids.get(String(id))).filter(Boolean);
    const favourites = tr(backup.favourites);
    data.favourites = [...new Set([...data.favourites, ...favourites])];
    for (const p of backup.playlists) {
      const name = String(p.name || '').trim();
      if (!name) continue;
      let list = data.playlists.find((x) => x.name === name);
      if (!list) {
        list = { name, songs: [], added: {}, sort: p.sort || 'CUSTOM', created: p.created || Date.now() };
        data.playlists.push(list);
      }
      list.songs = [...new Set([...list.songs, ...tr(p.songs)])];
      for (const [id, time] of Object.entries(p.added || {})) {
        const path = ids.get(String(id));
        if (path && !list.added[path]) list.added[path] = time;
      }
    }
    for (const [id, count] of Object.entries(backup.playCounts || {})) {
      const path = ids.get(String(id));
      if (path) data.playCounts[path] = Math.max(Number(count) || 0, data.playCounts[path] || 0);
    }
    return { playlists: backup.playlists.length, favourites: favourites.length, missing };
  }

  function emptyData() {
    return {
      folders: [], files: [], favourites: [], history: [], playCounts: {}, playlists: [], playlistsSort: 'CUSTOM',
      settings: {
        theme: 'system', volume: 1, speed: 1, shuffle: false, repeat: 'off', crossfade: false, crossfadeSeconds: 5,
        replayGain: false, eightD: false, eightDSeconds: 8, eqOn: false, eq: [0, 0, 0, 0, 0], bass: 0,
        visualizer: 'bars', bitrate: 192, autoUpdate: false, downloadKind: 'audio', downloadHeight: 1080,
      },
      resume: null,
    };
  }

  return { baseName, dirName, formatTime, groupSongs, byName, replayVolume, parseLrc, lyricsQuery, pickLyrics, makeBackup, restoreBackup, emptyData };
});
