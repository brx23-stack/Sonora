'use strict';

const $ = (id) => document.getElementById(id);
const el = (tag, props = {}, ...children) => {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children.filter((c) => c !== null && c !== undefined));
  return node;
};
const button = (text, onclick, props = {}) => el('button', { textContent: text, onclick: (e) => { e.stopPropagation(); onclick(e); }, ...props });
const NO_COVER = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="#1db954" d="M12 5v8a3 3 0 1 0 1 2V8h3V5z"/></svg>');
const mediaUrl = (path) => '/art?p=' + encodeURIComponent(path);

const TABS = [['all', 'All'], ['favourites', 'Favourites'], ['recent', 'Recent'], ['most', 'Most played'], ['albums', 'Albums'], ['artists', 'Artists'], ['folders', 'Folders'], ['playlists', 'Playlists'], ['online', 'Search'], ['download', 'Download'], ['convert', 'Convert']];
const GROUPS = { albums: 'album', artists: 'artist', folders: 'folder' };
const SORTS = { CUSTOM: 'Custom order', NAME: 'Name (A–Z)', DATE: 'Recently added' };
const PRESETS = { Flat: [0, 0, 0, 0, 0], Rock: [5, 3, -1, 3, 5], Pop: [-1, 2, 4, 2, -1], Jazz: [4, 2, -2, 2, 5], Classical: [4, 3, 0, 3, 4], Vocal: [-3, 0, 4, 3, 0] };

let data, player, songs = [];
const byPath = new Map();
let tab = 'all', openGroup = null, openPlaylist = null, loading = true;
let listened = 0, counted = false, countedPath = null, lastTick = performance.now();
let lyrics = null, lyricsFor = null;
let sleepTimer = null, sleepEndsAt = 0, saveTimer = null;

// ---- Saving ----

function snapshot() {
  return { ...data, resume: player.snapshot() || data.resume };
}
function save() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => window.sonora.save(snapshot()), 400);
}
setInterval(() => { if (player?.playing) save(); }, 5000);

function toast(message) {
  $('toast').textContent = message;
  $('toast').hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { $('toast').hidden = true; }, 3500);
}

// ---- Library ----

function addSongs(list) {
  for (const s of list) byPath.set(s.path, s);
  songs = [...byPath.values()].sort((a, b) => Logic.byName(a.title, b.title));
}

async function reload() {
  loading = true;
  render();
  try {
    const list = await window.sonora.scan(data.folders, data.files);
    // Keep whatever is queued, even if it came from "Open with".
    const queued = player.queue.map((p) => byPath.get(p)).filter(Boolean);
    byPath.clear();
    addSongs([...queued, ...list]);
  } catch (e) {
    console.error(e);
    toast("Couldn't read the music folders");
  }
  loading = false;
  render();
}

async function addFolder() {
  const folder = await window.sonora.pickFolder();
  if (!folder || data.folders.includes(folder)) return;
  data.folders.push(folder);
  save();
  await reload();
}

function keepFiles(list) {
  addSongs(list);
  data.files = [...new Set([...data.files, ...list.map((s) => s.path)])];
  save();
}

async function addFiles() {
  const list = await window.sonora.pickFiles();
  if (!list.length) return;
  keepFiles(list);
  if (openPlaylist) addToPlaylist(openPlaylist, list.map((s) => s.path));
  toast(`Added ${list.length} ${list.length === 1 ? 'file' : 'files'}`);
  render();
}

// ---- Favourites and playlists ----

function toggleFavourite(path) {
  const i = data.favourites.indexOf(path);
  if (i >= 0) data.favourites.splice(i, 1); else data.favourites.push(path);
  save();
  render();
}

const playlist = (name) => data.playlists.find((p) => p.name === name);

function addToPlaylist(name, paths) {
  const list = playlist(name);
  if (!list) return;
  for (const p of paths) {
    if (list.songs.includes(p)) continue;
    list.songs.push(p);
    list.added[p] = Date.now();
  }
  save();
}

function playlistSongs(list) {
  const found = list.songs.map((p) => byPath.get(p)).filter(Boolean);
  if (list.sort === 'NAME') found.sort((a, b) => Logic.byName(a.title, b.title));
  if (list.sort === 'DATE') found.sort((a, b) => (list.added[b.path] || 0) - (list.added[a.path] || 0));
  return found;
}

function showDialog(title, ...content) {
  const dialog = $('dialog');
  dialog.replaceChildren(el('h3', { textContent: title }), ...content);
  if (!dialog.open) dialog.showModal();
}
const closeDialog = () => $('dialog').close();

function newPlaylist(paths = []) {
  const input = el('input', { type: 'text', placeholder: 'Playlist name' });
  const create = () => {
    const name = input.value.trim();
    if (!name) return;
    if (!playlist(name)) data.playlists.push({ name, songs: [], added: {}, sort: 'CUSTOM', created: Date.now() });
    addToPlaylist(name, paths);
    save();
    closeDialog();
    render();
  };
  input.onkeydown = (e) => { if (e.key === 'Enter') create(); };
  showDialog('New playlist', input, el('div', { className: 'actions' }, button('Cancel', closeDialog), button('Create', create, { className: 'primary' })));
  input.focus();
}

function deletePlaylist(name) {
  showDialog('Delete playlist?', el('p', { textContent: `"${name}" will be removed. Your songs are not deleted.` }),
    el('div', { className: 'actions' }, button('Cancel', closeDialog), button('Delete', () => {
      data.playlists = data.playlists.filter((p) => p.name !== name);
      if (openPlaylist === name) openPlaylist = null;
      save();
      closeDialog();
      render();
    }, { className: 'primary' })));
}

// ---- Menus ----

function showMenu(event, items) {
  const menu = $('menu');
  menu.replaceChildren(...items.map(([text, action]) => button(text, () => { menu.hidden = true; action(); })));
  menu.hidden = false;
  menu.style.left = Math.min(event.clientX, innerWidth - menu.offsetWidth - 8) + 'px';
  menu.style.top = Math.max(8, Math.min(event.clientY, innerHeight - menu.offsetHeight - 8)) + 'px';
}
addEventListener('click', () => { $('menu').hidden = true; });

function songMenu(event, song) {
  const items = [
    ['Play next', () => player.playNext(song.path)],
    ['Add to queue', () => player.add(song.path)],
    ['Add to playlist…', () => showDialog('Add to playlist',
      ...data.playlists.map((p) => el('div', {}, button(p.name, () => { addToPlaylist(p.name, [song.path]); closeDialog(); render(); }))),
      el('div', { className: 'actions' }, button('Cancel', closeDialog), button('New playlist…', () => newPlaylist([song.path]))))],
    ['Show in folder', () => window.sonora.showInFolder(song.path)],
  ];
  if (openPlaylist) {
    items.push(['Remove from this playlist', () => {
      const list = playlist(openPlaylist);
      list.songs = list.songs.filter((p) => p !== song.path);
      delete list.added[song.path];
      save();
      render();
    }]);
  }
  showMenu(event, items);
}

// ---- Lists ----

// Covers are only read for rows that are on screen.
const lazy = new IntersectionObserver((entries) => {
  for (const entry of entries) {
    if (!entry.isIntersecting) continue;
    lazy.unobserve(entry.target);
    entry.target.src = entry.target.dataset.src;
  }
});

function cover(path, className = '') {
  const img = el('img', { alt: '', draggable: false, className: 'art ' + className });
  img.onerror = () => { img.onerror = null; img.src = NO_COVER; };
  if (path) { img.dataset.src = mediaUrl(path); lazy.observe(img); }
  return img;
}

// Rows are dragged with the pointer: the window keeps file drops for itself, so HTML drag and drop isn't available.
function dragRow(node, index, move) {
  node.dataset.drag = index;
  node.onpointerdown = (down) => {
    if (down.button !== 0 || down.target.closest('button')) return;
    let moved = false, over = null;
    const stopClick = (e) => { e.stopPropagation(); e.preventDefault(); };
    const track = (e) => {
      if (!moved && Math.abs(e.clientY - down.clientY) < 6) return;
      moved = true;
      node.classList.add('dragging');
      const hit = document.elementFromPoint(e.clientX, e.clientY)?.closest('[data-drag]');
      const next = hit && hit.parentElement === node.parentElement ? hit : null;
      if (next === over) return;
      over?.classList.remove('over');
      over = next;
      over?.classList.add('over');
    };
    const end = (e) => {
      removeEventListener('pointermove', track);
      removeEventListener('pointerup', end);
      removeEventListener('pointercancel', end);
      node.classList.remove('dragging');
      over?.classList.remove('over');
      if (!moved) return;
      // The click that follows a drag must not play the song.
      addEventListener('click', stopClick, { capture: true, once: true });
      setTimeout(() => removeEventListener('click', stopClick, true));
      if (e.type === 'pointerup' && over && over !== node) move(index, Number(over.dataset.drag));
    };
    addEventListener('pointermove', track);
    addEventListener('pointerup', end);
    addEventListener('pointercancel', end);
  };
}

function row(words, sub, onclick, ...extra) {
  const node = el('div', { className: 'row', tabIndex: 0, onclick }, ...extra.slice(0, 1),
    el('div', { className: 'words' }, el('span', { className: 'title', textContent: words }), el('span', { className: 'sub', textContent: sub })),
    ...extra.slice(1));
  node.onkeydown = (e) => { if (e.key === 'Enter' && e.target === node) onclick(e); };
  return node;
}

function songRow(song, index, list) {
  const favourite = data.favourites.includes(song.path);
  const format = song.path.split('.').pop().toUpperCase();
  const count = tab === 'most' ? ` • ${data.playCounts[song.path]} plays` : '';
  const node = row(song.title, `${format} • ${song.artist}${count}`, () => player.play(list.map((s) => s.path), index),
    cover(song.path),
    el('span', { className: 'sub', textContent: Logic.formatTime(song.duration) }),
    button(favourite ? '♥' : '♡', () => toggleFavourite(song.path), { className: 'heart' + (favourite ? ' on' : ''), title: 'Favourite' }),
    button('⋮', (e) => songMenu(e, song), { title: 'More options' }));
  node.dataset.path = song.path;
  node.oncontextmenu = (e) => { e.preventDefault(); songMenu(e, song); };
  if (song.path === player.current) node.classList.add('current');
  return node;
}

let pending = [];
// Long lists are added a screenful at a time.
function fill(rows) {
  pending = rows;
  $('list').replaceChildren();
  more();
}
function more() {
  $('list').append(...pending.splice(0, 100).map((make) => make()));
}
$('list').addEventListener('scroll', () => {
  const l = $('list');
  if (pending.length && l.scrollTop + l.clientHeight > l.scrollHeight - 600) more();
});

const empty = (text) => () => el('div', { className: 'empty', textContent: text });

function visibleSongs() {
  if (tab === 'favourites') return songs.filter((s) => data.favourites.includes(s.path));
  if (tab === 'recent') return data.history.map((p) => byPath.get(p)).filter(Boolean);
  if (tab === 'most') return songs.filter((s) => data.playCounts[s.path]).sort((a, b) => data.playCounts[b.path] - data.playCounts[a.path]).slice(0, 50);
  return songs;
}

function render() {
  if (!data) return;
  $('tabs').replaceChildren(...TABS.map(([id, name]) => button(name, () => {
    tab = id; openGroup = null; openPlaylist = null; $('list').scrollTop = 0; render();
  }, { className: 'nav' + (tab === id ? ' on' : '') })));

  const query = $('search').value.trim().toLowerCase();
  const matches = (s) => !query || [s.title, s.artist, s.album].some((v) => v.toLowerCase().includes(query));
  const heading = $('heading');
  const title = (text, ...actions) => heading.replaceChildren(el('b', { textContent: text }), el('span', { className: 'space' }), ...actions);
  const tabName = TABS.find(([id]) => id === tab)[1];
  const scrolled = $('list').scrollTop;
  let rows;

  const songList = (list, hint) => {
    const shown = list.filter(matches);
    return shown.length ? shown.map((s, i) => () => songRow(s, i, shown)) : [empty(loading ? 'Scanning…' : query ? 'No matches. Try a different search.' : hint)];
  };
  const playAll = (list) => button('▶ Play all', () => { const shown = list.filter(matches); if (shown.length) player.play(shown.map((s) => s.path), 0); });

  if (GROUPS[tab]) {
    const groups = Logic.groupSongs(songs, GROUPS[tab]);
    const group = groups.find((g) => g.key === openGroup);
    if (group) {
      let list = group.ids.map((p) => byPath.get(p));
      if (query && group.name.toLowerCase().includes(query)) list = list.map((s) => s); // searched by its name
      const all = query && group.name.toLowerCase().includes(query);
      title(group.name, button('← Back', () => { openGroup = null; render(); }), playAll(list));
      rows = all ? list.map((s, i) => () => songRow(s, i, list)) : songList(list, 'Nothing here');
    } else {
      const shown = groups.filter((g) => !query || g.name.toLowerCase().includes(query) || g.ids.some((p) => matches(byPath.get(p))));
      title(tabName);
      rows = shown.length ? shown.map((g) => () => row(g.name, g.detail, () => { openGroup = g.key; $('list').scrollTop = 0; render(); }, cover(g.ids[0]))) : [empty(loading ? 'Scanning…' : 'Nothing here')];
    }
  } else if (tab === 'playlists') {
    const list = playlist(openPlaylist);
    if (list) {
      const found = playlistSongs(list);
      const sort = el('select', { title: 'Sort', onchange: () => { list.sort = sort.value; save(); render(); } },
        ...Object.entries(SORTS).map(([value, textContent]) => el('option', { value, textContent, selected: list.sort === value })));
      title(list.name, button('← Back', () => { openPlaylist = null; render(); }), button('+ Add files', addFiles), sort, playAll(found));
      rows = songList(found, 'This playlist is empty. Use ⋮ on a song and choose Add to playlist.');
      // Drag to rearrange, in custom order and without a search.
      if (list.sort === 'CUSTOM' && !query && found.length) {
        rows = found.map((s, i) => () => {
          const node = songRow(s, i, found);
          dragRow(node, i, (from, to) => {
            const [moved] = list.songs.splice(list.songs.indexOf(found[from].path), 1);
            list.songs.splice(list.songs.indexOf(found[to].path) + (from < to ? 1 : 0), 0, moved);
            save();
            render();
          });
          return node;
        });
      }
    } else {
      const sort = el('select', { title: 'Sort playlists', onchange: () => { data.playlistsSort = sort.value; save(); render(); } },
        ...Object.entries(SORTS).map(([value, textContent]) => el('option', { value, textContent, selected: data.playlistsSort === value })));
      title('Playlists', sort, button('+ New playlist', () => newPlaylist(), { className: 'primary' }));
      const lists = data.playlists.filter((p) => !query || p.name.toLowerCase().includes(query));
      if (data.playlistsSort === 'NAME') lists.sort((a, b) => Logic.byName(a.name, b.name));
      if (data.playlistsSort === 'DATE') lists.sort((a, b) => b.created - a.created);
      rows = lists.length ? lists.map((p, i) => () => {
        const node = row(p.name, p.songs.length === 1 ? '1 song' : `${p.songs.length} songs`, () => { openPlaylist = p.name; render(); },
          cover(p.songs.find((s) => byPath.has(s))), button('🗑', () => deletePlaylist(p.name), { title: 'Delete playlist' }));
        if (data.playlistsSort === 'CUSTOM' && !query) {
          dragRow(node, i, (from, to) => {
            data.playlists.splice(to, 0, ...data.playlists.splice(from, 1));
            save();
            render();
          });
        }
        return node;
      }) : [empty('No playlists yet. Create one, then add songs from the ⋮ menu.')];
    }
  } else if (tab === 'online') {
    title('Search online');
    rows = [() => onlinePanel || buildOnline()];
  } else if (tab === 'download') {
    title('Download from a link');
    rows = [downloadPanel];
  } else if (tab === 'convert') {
    const rate = el('select', { onchange: () => { data.settings.bitrate = Number(rate.value); save(); } },
      ...[128, 192, 256, 320].map((v) => el('option', { value: v, textContent: v + ' kbps', selected: data.settings.bitrate === v })));
    title('Convert to MP3', rate);
    const list = songs.filter((s) => !s.path.toLowerCase().endsWith('.mp3') && matches(s));
    rows = list.length ? list.map((s) => () => row(s.title, s.path.split('.').pop().toUpperCase() + ' • ' + s.artist, () => {}, cover(s.path),
      button('Convert', async (e) => {
        const b = e.target;
        if (!await ensureTools(false)) return;
        b.disabled = true;
        b.textContent = 'Converting…';
        const result = await window.sonora.convert(s.path, data.settings.bitrate);
        b.textContent = result ? 'Done ✓' : 'Failed';
        toast(result ? `Saved to ${result.folder}` : "Couldn't convert that file");
        if (result) keepFiles(await window.sonora.addPaths([result.path]));
      }))) : [empty('Nothing to convert.')];
  } else {
    const list = visibleSongs();
    title(tabName, el('span', { textContent: loading ? 'Scanning…' : `${list.filter(matches).length} songs` }), playAll(list));
    const hints = { favourites: 'Tap the heart on a song to add it here.', recent: 'Songs you play will show up here.', most: 'A song counts after you listen to 30 seconds of it, or half if it is shorter.' };
    rows = songList(list, hints[tab] || 'No music found. Use Add folder to choose where your music is.');
  }

  fill(rows);
  while (pending.length && $('list').scrollHeight < scrolled + $('list').clientHeight) more();
  $('list').scrollTop = scrolled;
}

// ---- Player bar, queue and Now Playing ----

function updateSong() {
  const song = byPath.get(player.current);
  $('barTitle').textContent = $('nowTitle').textContent = song ? song.title : 'Nothing playing';
  $('barArtist').textContent = $('nowArtist').textContent = song ? song.artist : '';
  for (const img of [$('barArt'), $('nowArt')]) {
    img.onerror = () => { img.onerror = null; img.src = NO_COVER; };
    img.src = song ? mediaUrl(song.path) : NO_COVER;
  }
  for (const node of document.querySelectorAll('#list .row')) node.classList.toggle('current', node.dataset.path === player.current);
  if (song) {
    if (!isOnline(song.path)) data.history = [song.path, ...data.history.filter((p) => p !== song.path)].slice(0, 50);
    navigator.mediaSession.metadata = new MediaMetadata({ title: song.title, artist: song.artist, album: song.album });
    loadLyrics(song);
  }
  renderQueue();
}

function updateState() {
  $('toggle').textContent = player.playing ? '⏸' : '▶';
  navigator.mediaSession.playbackState = player.playing ? 'playing' : 'paused';
  const song = byPath.get(player.current);
  window.sonora.playing({ playing: player.playing, title: song?.title, artist: song?.artist });
}

function updateButtons() {
  const s = data.settings;
  $('shuffle').classList.toggle('on', s.shuffle);
  $('repeat').classList.toggle('on', s.repeat !== 'off');
  $('repeat').textContent = s.repeat === 'one' ? '↻1' : '↻';
  $('repeat').title = { off: 'Repeat off', all: 'Repeat all', one: 'Repeat one' }[s.repeat];
  $('eightD').classList.toggle('on', s.eightD);
  $('speed').value = String(s.speed);
  $('volume').value = String(Math.round(s.volume * 100));
  document.documentElement.dataset.theme = s.theme === 'system' ? (matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark') : s.theme;
}

function changed() {
  player.applySettings();
  updateButtons();
  save();
}

function updateTime() {
  const duration = player.duration;
  if (!$('seek').matches(':active')) {
    $('time').textContent = Logic.formatTime(player.position);
    $('seek').value = String(duration ? Math.round((player.position / duration) * 1000) : 0);
  }
  $('length').textContent = Logic.formatTime(duration);

  // A play counts after 30 seconds of listening, or half the song if it is shorter.
  const now = performance.now();
  if (player.current !== countedPath || (counted && player.position < 1 && data.settings.repeat === 'one')) {
    countedPath = player.current; listened = 0; counted = false;
  }
  if (player.playing) listened += Math.min(1, (now - lastTick) / 1000);
  lastTick = now;
  if (!counted && !isOnline(countedPath) && duration && listened >= Math.min(30, duration / 2)) {
    counted = true;
    data.playCounts[countedPath] = (data.playCounts[countedPath] || 0) + 1;
    save();
  }
  highlightLyrics();
}

function renderQueue() {
  if ($('queue').hidden) return;
  $('queueList').replaceChildren(...player.queue.map((path, i) => {
    const song = byPath.get(path);
    const node = row(song?.title || Logic.baseName(path), song?.artist || '', () => player.jump(i),
      cover(path), i === player.index ? el('span', { textContent: '♪' }) : button('✕', () => player.remove(i), { title: 'Remove' }));
    node.classList.toggle('current', i === player.index);
    dragRow(node, i, (from, to) => player.move(from, to));
    return node;
  }));
}

// ---- Lyrics ----

function showLyrics(text, message) {
  const lines = text ? Logic.parseLrc(text) : [];
  lyrics = lines.length ? lines : null;
  $('lyricsText').replaceChildren();
  if (lyrics) $('lyricsText').append(...lines.map((l) => el('p', { textContent: l.text || '♪', onclick: () => player.seek(l.time) })));
  else $('lyricsText').textContent = text || message || 'No lyrics saved for this song.';
  $('lyricsText').scrollTop = 0;
}

async function loadLyrics(song) {
  lyricsFor = song.path;
  showLyrics(null);
  const text = await window.sonora.lyricsLoad(song.path);
  if (lyricsFor === song.path && text) showLyrics(text);
}

function highlightLyrics() {
  if (!lyrics || $('nowPlaying').hidden) return;
  let index = -1;
  while (index + 1 < lyrics.length && lyrics[index + 1].time <= player.position + 0.2) index++;
  const nodes = $('lyricsText').children;
  const old = $('lyricsText').querySelector('.on');
  if (old === nodes[index]) return;
  old?.classList.remove('on');
  nodes[index]?.classList.add('on');
  nodes[index]?.scrollIntoView({ block: 'center', behavior: 'smooth' });
}

// ---- Visualizer ----

function draw() {
  requestAnimationFrame(draw);
  const style = data?.settings.visualizer;
  const canvas = $('visualizer');
  if ($('nowPlaying').hidden || !player) return;
  const g = canvas.getContext('2d');
  const { width: w, height: h } = canvas;
  g.clearRect(0, 0, w, h);
  g.fillStyle = g.strokeStyle = getComputedStyle(document.documentElement).getPropertyValue('--accent');
  if (style === 'off') { g.textAlign = 'center'; g.fillText('Visualizer off (click to turn on)', w / 2, h / 2); return; }
  const values = new Uint8Array(player.analyser.frequencyBinCount);
  if (style === 'wave') {
    player.analyser.getByteTimeDomainData(values);
    g.lineWidth = 2;
    g.beginPath();
    values.forEach((v, i) => g.lineTo((i / values.length) * w, (v / 255) * h));
    g.stroke();
    return;
  }
  player.analyser.getByteFrequencyData(values);
  for (let i = 0; i < 48; i++) {
    const v = values[Math.floor(Math.pow(i / 48, 1.8) * values.length * 0.7) + 1] / 255;
    if (style === 'circle') {
      const a = (i / 48) * Math.PI * 2;
      g.lineWidth = 4;
      g.beginPath();
      g.moveTo(w / 2 + Math.cos(a) * 24, h / 2 + Math.sin(a) * 24);
      g.lineTo(w / 2 + Math.cos(a) * (26 + v * 32), h / 2 + Math.sin(a) * (26 + v * 32));
      g.stroke();
    } else {
      g.fillRect((i * w) / 48, h - v * h, w / 48 - 3, v * h);
    }
  }
}

// ---- Settings ----

function setSleep(minutes) {
  clearTimeout(sleepTimer);
  sleepEndsAt = minutes ? Date.now() + minutes * 60000 : 0;
  if (minutes) sleepTimer = setTimeout(() => { sleepEndsAt = 0; player.pause(); }, minutes * 60000);
}

function settings() {
  const s = data.settings;
  const set = (key, value) => { s[key] = value; changed(); };
  const check = (text, key) => el('label', {}, el('span', { textContent: text }), el('input', { type: 'checkbox', checked: s[key], onchange: (e) => set(key, e.target.checked) }));
  const slider = (text, min, max, value, oninput) => el('label', {}, el('span', { textContent: text }), el('input', { type: 'range', min, max, step: 1, value, oninput: (e) => oninput(Number(e.target.value)) }));
  const choice = (text, options, value, onchange) => {
    const select = el('select', { onchange: () => onchange(select.value) }, ...options.map(([v, textContent]) => el('option', { value: v, textContent, selected: String(v) === String(value) })));
    return el('label', {}, el('span', { textContent: text }), select);
  };
  const minutesLeft = sleepEndsAt ? Math.ceil((sleepEndsAt - Date.now()) / 60000) : 0;
  const redraw = () => { const top = $('dialog').scrollTop; settings(); $('dialog').scrollTop = top; };

  showDialog('Settings',
    el('h4', { textContent: 'Music folders' }),
    ...data.folders.map((folder) => el('div', { className: 'line' }, el('span', { textContent: folder }), button('Remove', () => {
      data.folders = data.folders.filter((f) => f !== folder);
      save();
      redraw();
      reload();
    }))),
    button('Add folder', async () => { await addFolder(); redraw(); }),

    el('h4', { textContent: 'Playback' }),
    check('Crossfade between songs', 'crossfade'),
    slider('Crossfade length (1–12 s)', 1, 12, s.crossfadeSeconds, (v) => set('crossfadeSeconds', v)),
    check('Even out volume (ReplayGain)', 'replayGain'),
    check('8D audio (use headphones)', 'eightD'),
    slider('8D: seconds per circle (4–16)', 4, 16, s.eightDSeconds, (v) => set('eightDSeconds', v)),
    choice('Sleep timer', [[0, 'Off'], [15, '15 minutes'], [30, '30 minutes'], [45, '45 minutes'], [60, '60 minutes'], [90, '90 minutes']], 0, (v) => { setSleep(Number(v)); redraw(); }),
    minutesLeft ? el('small', { textContent: `Pausing in about ${minutesLeft} min. Choose Off to cancel.` }) : null,
    minutesLeft ? button('Cancel timer', () => { setSleep(0); redraw(); }) : null,

    el('h4', { textContent: 'Equalizer' }),
    check('Equalizer on', 'eqOn'),
    choice('Preset', [['', 'Custom'], ...Object.keys(PRESETS).map((k) => [k, k])], Object.keys(PRESETS).find((k) => String(PRESETS[k]) === String(s.eq)) || '', (v) => { if (PRESETS[v]) { s.eqOn = true; set('eq', [...PRESETS[v]]); redraw(); } }),
    ...EQ_BANDS.map((hz, i) => slider(hz >= 1000 ? `${hz / 1000} kHz` : `${hz} Hz`, -12, 12, s.eq[i], (v) => { s.eq[i] = v; changed(); })),
    slider('Bass boost', 0, 12, s.bass, (v) => set('bass', v)),

    el('h4', { textContent: 'Appearance' }),
    choice('Theme', [['system', 'System'], ['light', 'Light'], ['dark', 'Dark']], s.theme, (v) => set('theme', v)),

    el('h4', { textContent: 'Playlist backup' }),
    el('small', { textContent: 'Works with backups from the Android app. Music files are not included.' }),
    el('div', { className: 'line' },
      button('Back up', async () => {
        if (loading) return toast('Wait for the scan to finish');
        if (await window.sonora.exportBackup(JSON.stringify(Logic.makeBackup(data, songs), null, 2))) toast('Backup saved');
      }),
      button('Restore', async () => {
        if (loading) return toast('Wait for the scan to finish');
        const text = await window.sonora.importBackup();
        if (text === null) return;
        try {
          const r = Logic.restoreBackup(data, songs, JSON.parse(text));
          save();
          render();
          toast(`Restored ${r.playlists} playlists and ${r.favourites} favourites` + (r.missing ? `. ${r.missing} songs aren't on this computer.` : ''));
        } catch (e) {
          toast("Couldn't read that backup");
        }
      })),
    el('h4', { textContent: 'Downloader' }),
    check('Update yt-dlp and FFmpeg automatically', 'autoUpdate'),
    el('small', { textContent: 'When this is off, Sonora asks before updating. It looks once a day, and only after you have set up downloads.' }),

    el('h4', { textContent: 'About' }),
    el('small', { textContent: `Sonora ${window.sonora.version} • Made by brx23-stack` }),
    el('div', { className: 'line' },
      button('View on GitHub', () => window.sonora.openLink('repo')),
      button('Share Sonora', async () => {
        await navigator.clipboard.writeText('https://github.com/brx23-stack/Sonora/releases/tag/latest');
        toast('Download link copied');
      }),
      button('@brx23-stack', () => window.sonora.openLink('profile'))),
    el('div', { className: 'actions' }, button('Close', closeDialog, { className: 'primary' })));
}

// ---- Start ----

function command(name) {
  if (name === 'toggle') player.toggle();
  else if (name === 'next') player.next();
  else if (name === 'previous') player.previous();
}

function openSongs(list) {
  if (!list.length) return;
  addSongs(list);
  player.play(list.map((s) => s.path), 0);
  render();
}

function wire() {
  $('search').oninput = () => { $('list').scrollTop = 0; render(); };
  $('addFolder').onclick = addFolder;
  $('addFiles').onclick = addFiles;
  $('rescan').onclick = reload;
  $('settingsButton').onclick = settings;
  $('toggle').onclick = () => player.toggle();
  $('next').onclick = () => player.next();
  $('previous').onclick = () => player.previous();
  $('shuffle').onclick = () => { player.setShuffle(!data.settings.shuffle); updateButtons(); save(); };
  $('repeat').onclick = () => { data.settings.repeat = { off: 'all', all: 'one', one: 'off' }[data.settings.repeat]; changed(); };
  $('eightD').onclick = () => { data.settings.eightD = !data.settings.eightD; changed(); if (data.settings.eightD) toast('8D on. Use headphones.'); };
  $('speed').replaceChildren(...[0.5, 0.75, 1, 1.25, 1.5, 2].map((v) => el('option', { value: v, textContent: v + '×' })));
  $('speed').onchange = () => { data.settings.speed = Number($('speed').value); changed(); };
  $('volume').oninput = () => { data.settings.volume = Number($('volume').value) / 100; changed(); };
  $('seek').oninput = () => { $('time').textContent = Logic.formatTime(($('seek').value / 1000) * player.duration); };
  $('seek').onchange = () => player.seek(($('seek').value / 1000) * player.duration);
  $('nowButton').onclick = () => { $('nowPlaying').hidden = !$('nowPlaying').hidden; };
  $('closeNow').onclick = () => { $('nowPlaying').hidden = true; };
  $('queueButton').onclick = () => { $('queue').hidden = !$('queue').hidden; renderQueue(); };
  $('closeQueue').onclick = () => { $('queue').hidden = true; };
  $('clearUpcoming').onclick = () => player.clearUpcoming();
  $('visualizer').onclick = () => {
    const styles = ['bars', 'wave', 'circle', 'off'];
    data.settings.visualizer = styles[(styles.indexOf(data.settings.visualizer) + 1) % styles.length];
    save();
  };

  const song = () => byPath.get(player.current);
  $('findLyrics').onclick = async () => {
    const s = song();
    if (!s) return;
    showLyrics(null, 'Searching…');
    const result = await window.sonora.lyricsFind(s);
    if (lyricsFor === s.path) showLyrics(result.text, result.error ? "Couldn't reach the lyrics service. Check your internet connection." : 'No lyrics found for this song.');
  };
  $('importLyrics').onclick = async () => {
    const s = song();
    if (!s) return;
    const text = await window.sonora.lyricsImport(s.path);
    if (text !== null && lyricsFor === s.path) showLyrics(text);
  };
  $('removeLyrics').onclick = async () => {
    const s = song();
    if (!s) return;
    await window.sonora.lyricsRemove(s.path);
    showLyrics(null);
  };

  addEventListener('keydown', (e) => {
    if (e.target.closest('input, select, button, dialog, .row')) return;
    if (e.code === 'Space') { e.preventDefault(); player.toggle(); }
    else if (e.key === 'ArrowRight') player.seek(player.position + 5);
    else if (e.key === 'ArrowLeft') player.seek(player.position - 5);
    else if (e.key === 'Escape') { $('nowPlaying').hidden = true; $('queue').hidden = true; }
  });

  // Drop files or folders onto the window to add their songs.
  window.sonora.onDropped(async (paths) => {
    const list = await window.sonora.addPaths(paths);
    if (!list.length) return toast('No audio files there');
    keepFiles(list);
    if (openPlaylist) addToPlaylist(openPlaylist, list.map((s) => s.path));
    render();
  });

  // Keyboard media keys and the Windows media overlay.
  const media = navigator.mediaSession;
  media.setActionHandler('play', () => player.resume());
  media.setActionHandler('pause', () => player.pause());
  media.setActionHandler('previoustrack', () => player.previous());
  media.setActionHandler('nexttrack', () => player.next());
  media.setActionHandler('seekto', (d) => player.seek(d.seekTime));
}

async function start() {
  data = await window.sonora.load();
  player = new Player(data.settings, (p) => byPath.get(p), (event) => {
    if (event === 'time') updateTime();
    else if (event === 'song') { updateSong(); updateState(); save(); }
    else if (event === 'state') { updateState(); save(); }
    else if (event === 'queue') { renderQueue(); save(); }
    else if (event === 'error') toast("Couldn't play that file, skipping it");
  });
  wire();
  updateButtons();
  await player.init();
  window.sonora.onCommand(command);
  window.sonora.onOpen(openSongs);
  // Save where the music was before the window closes.
  window.sonora.onClosing(async () => {
    try { if (!loading) await window.sonora.save(snapshot()); } finally { window.sonora.quit(); }
  });
  wireDownloads();
  const resume = data.resume;
  await reload();
  const opened = await window.sonora.ready();
  if (opened.length) openSongs(opened);
  else player.restore(resume);
  render();
  requestAnimationFrame(draw);
  checkForUpdate();
}

start();
