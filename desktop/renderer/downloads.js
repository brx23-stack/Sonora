'use strict';

// The Download tab, and setting up the helper programs. Uses the helpers in app.js.

const jobs = new Map();
let nextJob = 1, panel = null, setupText = null;

const SIZES = { converter: 'about 90 MB', downloader: 'about 160 MB' };

/** Asks before fetching anything. Resolves to true when the programs are ready. */
async function ensureTools(downloader) {
  const status = await window.sonora.toolsStatus();
  if (downloader ? status.downloader : status.converter) return true;
  const what = downloader
    ? 'Downloading needs yt-dlp, FFmpeg and the Deno JavaScript engine.'
    : 'Converting needs FFmpeg.';
  return new Promise((resolve) => {
    const dialog = $('dialog');
    let busy = false;
    const finish = (ok) => { busy = false; setupText = null; dialog.onclose = dialog.oncancel = null; closeDialog(); resolve(ok); };
    const start = async () => {
      busy = true;
      setupText = el('p', { textContent: 'Starting…' });
      showDialog('Setting up', setupText, el('small', { textContent: 'Keep Sonora open until this finishes.' }));
      try {
        await window.sonora.toolsInstall(downloader);
        finish(true);
      } catch (error) {
        setupText = null;
        busy = false;
        showDialog('Setup failed', el('p', { textContent: String(error) }),
          el('div', { className: 'actions' }, button('Close', () => finish(false)), button('Try again', start, { className: 'primary' })));
      }
    };
    showDialog('One-time download',
      el('p', { textContent: `${what} They are fetched from their official GitHub releases (${SIZES[downloader ? 'downloader' : 'converter']}) and kept for next time.` }),
      el('div', { className: 'actions' }, button('Not now', () => finish(false)), button('Download', start, { className: 'primary' })));
    dialog.oncancel = (e) => { if (busy) e.preventDefault(); };
    dialog.onclose = () => { if (!busy) finish(false); };
  });
}

async function updateTools(items) {
  toast(`Updating ${items.map((i) => i.name).join(' and ')}…`);
  for (const item of items) {
    try {
      await item.run();
    } catch (error) {
      toast(`${item.name}: ${error}`);
      refreshVersion();
      return;
    }
  }
  toast(`${items.map((i) => i.name).join(' and ')} up to date`);
  refreshVersion();
}

/**
 * Looks for newer yt-dlp and FFmpeg: updates them if the user chose that, otherwise asks.
 * Finishes once any question has been answered, so a download can wait for it.
 */
async function checkForUpdate(asked = false) {
  const today = new Date().toDateString();
  if (!asked && data.lastUpdateCheck === today) return;
  const status = await window.sonora.toolsStatus();
  if (!status.downloader) return;
  const items = [];
  let failed = false;
  try {
    const latest = await window.sonora.ytdlpCheck();
    if (latest) items.push({ name: `yt-dlp ${latest}`, run: () => window.sonora.ytdlpUpdate() });
  } catch { failed = true; }
  try {
    if (await window.sonora.ffmpegCheck()) items.push({ name: 'FFmpeg', run: () => window.sonora.ffmpegUpdate() });
  } catch { failed = true; }
  if (failed && !items.length) { if (asked) toast("Couldn't check. Are you online?"); return; }
  data.lastUpdateCheck = today;
  save();
  if (!items.length) { if (asked) toast('yt-dlp and FFmpeg are already the newest versions'); return; }
  if (data.settings.autoUpdate) return updateTools(items);
  const dialog = $('dialog');
  const names = items.map((i) => i.name).join(' and ');
  if (dialog.open) return toast(`${names} can be updated (Download tab)`);
  await new Promise((resolve) => {
    let updating = false;
    dialog.addEventListener('close', () => { if (!updating) resolve(); }, { once: true });
    showDialog('Update downloader tools?',
      el('p', { textContent: `${names} can be updated. Updating keeps downloads and conversion working when sites change. Sonora itself isn't changed.` }),
      el('div', { className: 'actions' }, button('Not now', closeDialog),
        button('Update', () => { updating = true; closeDialog(); updateTools(items).then(resolve); }, { className: 'primary' })));
  });
}

async function refreshVersion() {
  if (!panel) return;
  const status = await window.sonora.toolsStatus();
  panel.querySelector('.version').textContent = status.version ? `yt-dlp ${status.version}` : 'yt-dlp is not set up yet';
}

async function startDownload(request) {
  if (!await ensureTools(true)) return;
  await checkForUpdate();
  refreshVersion();
  const id = nextJob++;
  const job = { id, request, node: el('div', { className: 'job' }), state: 'running', percent: 0, speed: '', files: [], message: '' };
  jobs.set(id, job);
  panel.querySelector('.jobs').prepend(job.node);
  drawJob(job);
  await window.sonora.download({ id, ...request });
}

function drawJob(job) {
  const running = job.state === 'running';
  const status = {
    running: `${Math.round(job.percent)}%${job.total ? ` • ${size(job.downloaded)} of ${size(job.total)}` : ''} ${job.speed}`,
    done: `Saved ${job.files.length === 1 ? baseOf(job.files[0]) : job.files.length + ' files'}`,
    failed: job.message,
    cancelled: 'Cancelled',
  }[job.state];
  const again = () => { job.node.remove(); jobs.delete(job.id); startDownload(job.request); };
  job.node.className = 'job ' + job.state;
  job.node.replaceChildren(...[
    el('div', { className: 'words' },
      el('span', { className: 'title', textContent: job.request.url }),
      el('span', { className: 'sub', textContent: job.state === 'done' && job.message ? `${status}. ${job.message}` : status }),
      running ? el('progress', { max: 100, value: job.percent }) : null),
    running ? button('Cancel', () => window.sonora.cancelDownload(job.id)) : null,
    job.state === 'failed' || job.state === 'cancelled' || (job.state === 'done' && job.message) ? button('Retry', again) : null,
    job.files.length ? button('Show in folder', () => window.sonora.showInFolder(job.files[0])) : null,
  ].filter(Boolean));
}

/** 1536 -> "1.5 KB", up to GB. */
function size(bytes) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  while (bytes >= 1024 && i < units.length - 1) { bytes /= 1024; i++; }
  return `${bytes >= 100 || i === 0 ? Math.round(bytes) : bytes.toFixed(1)} ${units[i]}`;
}

const baseOf = (path) => path.split(/[\\/]/).pop();

async function downloadEvent(event) {
  const job = jobs.get(event.id);
  if (!job) return;
  Object.assign(job, event);
  drawJob(job);
  if (job.state === 'done' && job.request.kind === 'audio') {
    keepFiles(await window.sonora.addPaths(job.files));
    if (tab !== 'download') render();
    toast('Added to your library');
  }
}

/** Built once, so what has been typed stays while you look at other tabs. */
function downloadPanel() {
  if (panel) return panel;
  const url = el('input', { type: 'text', className: 'link', placeholder: 'Paste a link (https://…)', ariaLabel: 'Link to download' });
  const kind = el('select', { ariaLabel: 'Audio or video' },
    el('option', { value: 'audio', textContent: 'Audio (MP3)' }), el('option', { value: 'video', textContent: 'Video (MP4)' }));
  const height = el('select', { ariaLabel: 'Video quality' },
    ...[[0, 'Best'], [2160, '4K'], [1080, '1080p'], [720, '720p'], [480, '480p']].map(([value, textContent]) => el('option', { value, textContent })));
  const playlist = el('input', { type: 'checkbox' });
  kind.value = data.settings.downloadKind;
  height.value = String(data.settings.downloadHeight);
  height.hidden = kind.value !== 'video';
  kind.onchange = () => { data.settings.downloadKind = kind.value; height.hidden = kind.value !== 'video'; save(); };
  height.onchange = () => { data.settings.downloadHeight = Number(height.value); save(); };
  const start = () => {
    const link = url.value.trim();
    if (!/^https?:\/\/\S+$/.test(link)) return toast('Paste a link that starts with http:// or https://');
    url.value = '';
    startDownload({ url: link, kind: kind.value, height: Number(height.value), playlist: playlist.checked });
  };
  url.onkeydown = (e) => { if (e.key === 'Enter') start(); };
  panel = el('div', { className: 'downloads' },
    el('div', { className: 'form' }, url, kind, height, button('Download', start, { className: 'primary' })),
    el('label', {}, playlist, el('span', { textContent: ' Get the whole playlist' })),
    el('p', { className: 'sub', textContent: 'Audio goes to Music\\Sonora and video to Videos\\Sonora. Only download what you are allowed to save.' }),
    el('div', { className: 'jobs' }),
    el('div', { className: 'form' }, el('span', { className: 'sub version' }), button('Check for updates', () => checkForUpdate(true))));
  setTimeout(refreshVersion);
  return panel;
}

function wireDownloads() {
  window.sonora.onDownload(downloadEvent);
  window.sonora.onSetup(({ name, percent }) => { if (setupText) setupText.textContent = `Downloading ${name}… ${percent}%`; });
}
