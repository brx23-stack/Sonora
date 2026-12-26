'use strict';

// Everything the screens ask of the computer. The work itself is done in Rust (src-tauri/src).
(() => {
  const { invoke } = window.__TAURI__.core;
  const { listen } = window.__TAURI__.event;
  const on = (name) => (fn) => listen(name, (event) => fn(event.payload));

  window.sonora = {
    version: '',
    async load() {
      const { saved, musicFolder, version } = await invoke('load');
      window.sonora.version = version;
      const empty = Logic.emptyData();
      if (saved) return { ...empty, ...saved, settings: { ...empty.settings, ...saved.settings } };
      empty.folders = [musicFolder];
      return empty;
    },
    save: (data) => invoke('save', { data }),
    scan: (folders, files) => invoke('scan', { folders, files }),
    addPaths: (paths) => invoke('add_paths', { paths }),
    ready: () => invoke('ready'),
    pickFolder: () => invoke('pick_folder'),
    pickFiles: () => invoke('pick_files'),
    showInFolder: (path) => invoke('show_in_folder', { path }),
    openLink: (target) => invoke('open_link', { target }),
    exportBackup: (text) => invoke('export_backup', { text }),
    importBackup: () => invoke('import_backup'),

    lyricsLoad: (song) => invoke('lyrics_load', { song }),
    lyricsImport: (song) => invoke('lyrics_import', { song }),
    lyricsRemove: (song) => invoke('lyrics_remove', { song }),
    async lyricsFind(song) {
      const query = Logic.lyricsQuery(song.title);
      if (!query) return { text: null };
      try {
        const best = Logic.pickLyrics(await invoke('lyrics_search', { query }), song);
        if (!best) return { text: null };
        const text = best.syncedLyrics || best.plainLyrics;
        await invoke('lyrics_save', { song: song.path, text });
        return { text };
      } catch {
        return { error: true };
      }
    },

    toolsStatus: () => invoke('tools_status'),
    toolsInstall: (downloader) => invoke('tools_install', { downloader }),
    ytdlpCheck: () => invoke('ytdlp_check'),
    ytdlpUpdate: () => invoke('ytdlp_update'),
    ffmpegCheck: () => invoke('ffmpeg_check'),
    ffmpegUpdate: () => invoke('ffmpeg_update'),
    onlineSearch: (query) => invoke('online_search', { query }),
    onlineStream: (id) => invoke('online_stream', { id }),
    convert: (path, bitrate) => invoke('convert', { path, bitrate }),
    download: (request) => invoke('download', request),
    cancelDownload: (id) => invoke('download_cancel', { id }),

    playing: (state) => invoke('playing', state),
    quit: () => invoke('quit'),
    onCommand: on('command'),
    onOpen: on('open-songs'),
    onClosing: on('closing'),
    onDownload: on('download'),
    onSetup: on('setup'),
    onDropped: (fn) => listen('tauri://drag-drop', (event) => fn(event.payload.paths)),
  };
})();
