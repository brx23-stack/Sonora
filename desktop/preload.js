const { contextBridge, ipcRenderer, webUtils } = require('electron');

const invoke = (name) => (...args) => ipcRenderer.invoke(name, ...args);

contextBridge.exposeInMainWorld('sonora', {
  load: invoke('load'),
  save: invoke('save'),
  saveNow: (data) => ipcRenderer.sendSync('save-now', data),
  scan: invoke('scan'),
  pickFolder: invoke('pick-folder'),
  pickFiles: invoke('pick-files'),
  dropped: (files) => ipcRenderer.invoke('add-paths', [...files].map((f) => webUtils.getPathForFile(f))),
  showInFolder: invoke('show-in-folder'),
  exportBackup: invoke('export-backup'),
  importBackup: invoke('import-backup'),
  lyricsLoad: invoke('lyrics-load'),
  lyricsFind: invoke('lyrics-find'),
  lyricsImport: invoke('lyrics-import'),
  lyricsRemove: invoke('lyrics-remove'),
  convert: invoke('convert'),
  playing: (state) => ipcRenderer.send('playing', state),
  onCommand: (fn) => ipcRenderer.on('command', (_e, command) => fn(command)),
  onOpen: (fn) => ipcRenderer.on('open-songs', (_e, songs) => fn(songs)),
  ready: invoke('ready'),
});
