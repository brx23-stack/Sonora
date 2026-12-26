'use strict';

// The Search tab: find a song online, play it straight away, or save it. Uses the helpers in app.js.

let onlinePanel = null;

/** Where an online song lives in the player. It is never part of the library. */
const onlinePath = (id) => 'online:' + id;
const isOnline = (path) => typeof path === 'string' && path.startsWith('online:');

async function playOnline(hit, status) {
  status.textContent = `Finding "${hit.title}"…`;
  try {
    await window.sonora.onlineStream(hit.id);
    const path = onlinePath(hit.id);
    byPath.set(path, { path, mtime: 0, title: hit.title, artist: hit.artist, album: 'Online', albumArtist: '', track: 0, disc: 0, duration: hit.seconds, gain: null });
    player.play([path]);
    status.textContent = '';
  } catch (error) {
    status.textContent = String(error);
  }
}

function buildOnline() {
  const query = el('input', { type: 'search', className: 'link', placeholder: 'Search songs online' });
  const status = el('p', { className: 'sub' });
  const results = el('div', { className: 'results' });
  let busy = false;

  const search = async () => {
    const text = query.value.trim();
    if (!text || busy) return;
    if (!await ensureTools(true)) return;
    busy = true;
    status.textContent = 'Searching…';
    results.replaceChildren();
    try {
      const hits = await window.sonora.onlineSearch(text);
      status.textContent = hits.length ? '' : `Nothing found for "${text}"`;
      results.replaceChildren(...hits.map((hit) => row(hit.title,
        hit.seconds ? `${hit.artist} • ${Logic.formatTime(hit.seconds)}` : hit.artist,
        () => playOnline(hit, status),
        null,
        button('Save', () => {
          startDownload({ url: `https://www.youtube.com/watch?v=${hit.id}`, kind: 'audio', height: 0, playlist: false });
          toast(`Saving "${hit.title}". Progress is in the Download tab.`);
        }, { title: 'Save to your music' }))));
    } catch (error) {
      status.textContent = String(error);
    } finally {
      busy = false;
    }
  };
  query.onkeydown = (e) => { if (e.key === 'Enter') search(); };
  onlinePanel = el('div', { className: 'downloads' },
    el('div', { className: 'form' }, query, button('Search', search, { className: 'primary' })),
    el('p', { className: 'sub', textContent: 'Songs play straight from the internet and are only saved if you press Save. Only save what you are allowed to keep.' }),
    status, results);
  return onlinePanel;
}
