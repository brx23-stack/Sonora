const { app, BrowserWindow, dialog, ipcMain, nativeImage, protocol, shell, Menu } = require('electron');
const fs = require('fs');
const fsp = require('fs/promises');
const path = require('path');
const crypto = require('crypto');
const { Readable } = require('stream');
const { execFile } = require('child_process');
const Logic = require('./renderer/logic');

const AUDIO = { '.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.aac': 'audio/aac', '.flac': 'audio/flac', '.wav': 'audio/wav', '.ogg': 'audio/ogg', '.opus': 'audio/ogg' };
const PAGES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css' };
const isAudio = (p) => Object.hasOwn(AUDIO, path.extname(p).toLowerCase());

// Only songs that have been listed can be read through the app:// address.
const known = new Set();
let win = null;
let pageReady = false;
let waiting = audioArguments(process.argv);

if (process.env.SONORA_DATA) app.setPath('userData', process.env.SONORA_DATA);
const dataFile = () => path.join(app.getPath('userData'), 'sonora.json');
const cacheFile = () => path.join(app.getPath('userData'), 'library-cache.json');
const lyricsFile = (song) => path.join(app.getPath('userData'), 'lyrics', crypto.createHash('sha1').update(song).digest('hex') + '.lrc');

protocol.registerSchemesAsPrivileged([{ scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } }]);

function audioArguments(argv) {
  return argv.slice(1).filter((a) => !a.startsWith('-') && isAudio(a) && fs.existsSync(a)).map((a) => path.resolve(a));
}

function readJson(file, fallback) {
  try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch { return fallback; }
}

// Written to a temporary file first, so a crash can't leave half a file.
function writeJson(file, value) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file + '.tmp', JSON.stringify(value));
  fs.renameSync(file + '.tmp', file);
}

function loadData() {
  const empty = Logic.emptyData();
  if (fs.existsSync(dataFile())) {
    const saved = readJson(dataFile(), null);
    if (saved) return { ...empty, ...saved, settings: { ...empty.settings, ...saved.settings } };
    // Keep a damaged file instead of overwriting the playlists in it.
    fs.copyFileSync(dataFile(), dataFile() + '.damaged');
  }
  empty.folders = [app.getPath('music')];
  return empty;
}

// ---- Library ----

async function walk(folder, out, depth = 0) {
  let entries;
  try { entries = await fsp.readdir(folder, { withFileTypes: true }); } catch { return; }
  for (const entry of entries) {
    const full = path.join(folder, entry.name);
    if (entry.isDirectory()) { if (depth < 12 && !entry.name.startsWith('.')) await walk(full, out, depth + 1); }
    else if (entry.isFile() && isAudio(full)) out.add(full);
  }
}

function gainFrom(metadata) {
  const track = metadata.common.replaygain_track_gain;
  if (track && typeof track.dB === 'number') return track.dB;
  for (const tags of Object.values(metadata.native || {})) {
    for (const tag of tags) {
      if (String(tag.id).toUpperCase() === 'R128_TRACK_GAIN') {
        const value = Number(tag.value);
        if (isFinite(value)) return value / 256 + 5;
      }
    }
  }
  return null;
}

async function readSong(file, mtime) {
  const song = { path: file, mtime, title: path.basename(file, path.extname(file)), artist: 'Unknown artist', album: 'Unknown album', albumArtist: '', track: 0, disc: 0, duration: 0, gain: null };
  try {
    const { parseFile } = await import('music-metadata');
    let metadata = await parseFile(file, { skipCovers: true });
    if (!metadata.format.duration) metadata = await parseFile(file, { skipCovers: true, duration: true });
    const c = metadata.common;
    Object.assign(song, {
      title: c.title || song.title, artist: c.artist || song.artist, album: c.album || song.album,
      albumArtist: c.albumartist || '', track: c.track?.no || 0, disc: c.disk?.no || 0,
      duration: metadata.format.duration || 0, gain: gainFrom(metadata),
    });
  } catch { /* Unreadable tags: still list the file under its name. */ }
  return song;
}

async function readSongs(files) {
  const cache = readJson(cacheFile(), {});
  const list = [...files];
  const songs = [];
  let next = 0;
  async function worker() {
    while (next < list.length) {
      const file = list[next++];
      let stat;
      try { stat = await fsp.stat(file); } catch { continue; }
      const cached = cache[file];
      const song = cached && cached.mtime === stat.mtimeMs ? cached : await readSong(file, stat.mtimeMs);
      cache[file] = song;
      known.add(file);
      songs.push(song);
    }
  }
  await Promise.all(Array.from({ length: 6 }, worker));
  writeJson(cacheFile(), cache);
  return songs.sort((a, b) => Logic.byName(a.title, b.title));
}

async function scan(folders, files) {
  const found = new Set();
  for (const folder of folders) await walk(folder, found);
  for (const file of files) if (isAudio(file)) found.add(file);
  return readSongs(found);
}

// ---- Serving the window, songs and covers ----

function serveFile(file, type, request) {
  let size;
  try { size = fs.statSync(file).size; } catch { return new Response('Not found', { status: 404 }); }
  const headers = { 'Content-Type': type, 'Accept-Ranges': 'bytes' };
  const range = /bytes=(\d*)-(\d*)/.exec(request.headers.get('range') || '');
  let start = 0, end = size - 1, status = 200;
  if (range && (range[1] || range[2])) {
    if (range[1]) { start = Number(range[1]); if (range[2]) end = Math.min(end, Number(range[2])); }
    else start = Math.max(0, size - Number(range[2]));
    if (start > end) return new Response(null, { status: 416, headers: { 'Content-Range': `bytes */${size}` } });
    status = 206;
    headers['Content-Range'] = `bytes ${start}-${end}/${size}`;
  }
  headers['Content-Length'] = String(Math.max(0, end - start + 1));
  const body = size ? Readable.toWeb(fs.createReadStream(file, { start, end })) : null;
  return new Response(body, { status, headers });
}

async function handle(request) {
  const url = new URL(request.url);
  if (url.pathname === '/media' || url.pathname === '/art') {
    const file = url.searchParams.get('p');
    if (!known.has(file)) return new Response('Not allowed', { status: 403 });
    if (url.pathname === '/media') return serveFile(file, AUDIO[path.extname(file).toLowerCase()], request);
    try {
      const { parseFile, selectCover } = await import('music-metadata');
      const cover = selectCover((await parseFile(file)).common.picture);
      if (cover) return new Response(Buffer.from(cover.data), { headers: { 'Content-Type': cover.format } });
    } catch { /* no cover */ }
    return new Response('No cover', { status: 404 });
  }
  const name = url.pathname === '/' ? 'index.html' : path.basename(url.pathname);
  const type = PAGES[path.extname(name)];
  if (!type) return new Response('Not found', { status: 404 });
  return serveFile(path.join(__dirname, 'renderer', name), type, request);
}

// ---- Window ----

function thumbar(playing) {
  if (process.platform !== 'win32' || !win) return;
  const icon = (n) => nativeImage.createFromPath(path.join(__dirname, 'assets', n + '.png'));
  const send = (c) => () => win.webContents.send('command', c);
  win.setThumbarButtons([
    { tooltip: 'Previous', icon: icon('previous'), click: send('previous') },
    { tooltip: playing ? 'Pause' : 'Play', icon: icon(playing ? 'pause' : 'play'), click: send('toggle') },
    { tooltip: 'Next', icon: icon('next'), click: send('next') },
  ]);
}

function createWindow() {
  Menu.setApplicationMenu(null);
  win = new BrowserWindow({
    width: 1100, height: 760, minWidth: 720, minHeight: 520, backgroundColor: '#121212', title: 'Sonora',
    icon: path.join(__dirname, 'assets', 'icon.png'),
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true, backgroundThrottling: false },
  });
  win.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  win.loadURL('app://sonora/');
  win.on('closed', () => { win = null; });
}

async function openInWindow(files) {
  if (!files.length) return;
  if (!pageReady || !win) { waiting.push(...files); return; }
  win.webContents.send('open-songs', await readSongs(new Set(files)));
}

function handlers() {
  ipcMain.handle('load', () => {
    const data = loadData();
    data.files.forEach((f) => known.add(f));
    return data;
  });
  ipcMain.handle('save', (_e, data) => writeJson(dataFile(), data));
  ipcMain.on('save-now', (e, data) => { writeJson(dataFile(), data); e.returnValue = true; });
  ipcMain.handle('ready', () => { pageReady = true; const files = waiting; waiting = []; return readSongs(new Set(files)); });
  ipcMain.handle('scan', (_e, folders, files) => scan(folders, files));
  ipcMain.handle('pick-folder', async () => {
    const r = await dialog.showOpenDialog(win, { properties: ['openDirectory'] });
    return r.canceled ? null : r.filePaths[0];
  });
  ipcMain.handle('pick-files', async () => {
    const r = await dialog.showOpenDialog(win, { properties: ['openFile', 'multiSelections'], filters: [{ name: 'Audio', extensions: Object.keys(AUDIO).map((e) => e.slice(1)) }] });
    return r.canceled ? [] : readSongs(new Set(r.filePaths));
  });
  ipcMain.handle('add-paths', (_e, paths) => readSongs(new Set(paths.filter(isAudio))));
  ipcMain.handle('show-in-folder', (_e, file) => { if (known.has(file)) shell.showItemInFolder(file); });

  ipcMain.handle('export-backup', async (_e, text) => {
    const r = await dialog.showSaveDialog(win, { defaultPath: 'sonora-backup.json', filters: [{ name: 'Backup', extensions: ['json'] }] });
    if (r.canceled) return false;
    await fsp.writeFile(r.filePath, text);
    return true;
  });
  ipcMain.handle('import-backup', async () => {
    const r = await dialog.showOpenDialog(win, { properties: ['openFile'], filters: [{ name: 'Backup', extensions: ['json'] }] });
    return r.canceled ? null : fsp.readFile(r.filePaths[0], 'utf8');
  });

  const saveLyrics = async (song, text) => {
    await fsp.mkdir(path.dirname(lyricsFile(song)), { recursive: true });
    await fsp.writeFile(lyricsFile(song), text);
    return text;
  };
  ipcMain.handle('lyrics-load', async (_e, song) => {
    try { return await fsp.readFile(lyricsFile(song), 'utf8'); } catch { /* none saved */ }
    // A .lrc file next to the song also counts.
    if (!known.has(song)) return null;
    try { return await fsp.readFile(song.slice(0, -path.extname(song).length) + '.lrc', 'utf8'); } catch { return null; }
  });
  ipcMain.handle('lyrics-find', async (_e, song) => {
    const query = Logic.lyricsQuery(song.title);
    if (!query) return { text: null };
    try {
      const response = await fetch('https://lrclib.net/api/search?q=' + encodeURIComponent(query), { headers: { 'User-Agent': 'Sonora desktop music player' }, signal: AbortSignal.timeout(15000) });
      if (!response.ok) return { error: true };
      const best = Logic.pickLyrics(await response.json(), song);
      return { text: best ? await saveLyrics(song.path, best.syncedLyrics || best.plainLyrics) : null };
    } catch { return { error: true }; }
  });
  ipcMain.handle('lyrics-import', async (_e, song) => {
    const r = await dialog.showOpenDialog(win, { properties: ['openFile'], filters: [{ name: 'Lyrics', extensions: ['lrc', 'txt'] }] });
    return r.canceled ? null : saveLyrics(song, await fsp.readFile(r.filePaths[0], 'utf8'));
  });
  ipcMain.handle('lyrics-remove', (_e, song) => fsp.rm(lyricsFile(song), { force: true }));

  ipcMain.handle('convert', async (_e, file, bitrate) => {
    if (!known.has(file)) return { ok: false };
    const ffmpeg = (process.env.SONORA_FFMPEG || require('ffmpeg-static')).replace('app.asar', 'app.asar.unpacked');
    const folder = path.join(app.getPath('music'), 'Sonora');
    await fsp.mkdir(folder, { recursive: true });
    const base = path.basename(file, path.extname(file));
    let target = path.join(folder, base + '.mp3');
    for (let i = 2; fs.existsSync(target); i++) target = path.join(folder, `${base} (${i}).mp3`);
    const rate = [128, 192, 256, 320].includes(bitrate) ? bitrate : 192;
    return new Promise((resolve) => {
      execFile(ffmpeg, ['-nostdin', '-n', '-i', file, '-vn', '-codec:a', 'libmp3lame', '-b:a', `${rate}k`, '-map_metadata', '0', target], { maxBuffer: 16 * 1024 * 1024 }, (error) => {
        if (error) { fs.rm(target, { force: true }, () => {}); resolve({ ok: false }); }
        else resolve({ ok: true, path: target, folder: path.join(app.getPath('music'), 'Sonora') });
      });
    });
  });

  ipcMain.on('playing', (_e, state) => {
    if (!win) return;
    win.setTitle(state.title ? `${state.title} – ${state.artist}` : 'Sonora');
    thumbar(state.playing);
  });
}

// A second launch (for example "Open with") hands its file to the window that is already open.
if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', (_e, argv) => {
    if (win) { if (win.isMinimized()) win.restore(); win.focus(); }
    openInWindow(audioArguments(argv));
  });
  app.setAppUserModelId('com.sonora.player');
  app.whenReady().then(() => {
    protocol.handle('app', handle);
    handlers();
    createWindow();
  });
  app.on('window-all-closed', () => app.quit());
}
