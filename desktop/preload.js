'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('adove', {
  info: () => ipcRenderer.invoke('app:info'),
  pickFolder: () => ipcRenderer.invoke('app:pick-folder'),
  pickFile: () => ipcRenderer.invoke('app:pick-file'),
  listAudio: (folder) => ipcRenderer.invoke('app:list-audio', folder),
  openPath: (target) => ipcRenderer.invoke('app:open-path', target),
  showInFolder: (file) => ipcRenderer.invoke('app:open-folder-of', file),

  transcribe: (options) => ipcRenderer.invoke('job:transcribe', options),
  rebuild: (options) => ipcRenderer.invoke('job:rebuild', options),
  download: (options) => ipcRenderer.invoke('dl:start', options),
  exportFiles: (options) => ipcRenderer.invoke('dl:export', options),
  pipeline: (options) => ipcRenderer.invoke('pipe:start', options),
  cancel: (jobId) => ipcRenderer.invoke('job:cancel', jobId),

  ollamaStatus: () => ipcRenderer.invoke('ollama:status'),
  ollamaStart: () => ipcRenderer.invoke('ollama:start'),

  engineStatus: () => ipcRenderer.invoke('engine:status'),
  engineInstall: (options) => ipcRenderer.invoke('engine:install', options),

  onLog: (callback) => ipcRenderer.on('job:log', (_e, payload) => callback(payload)),
  onProgress: (callback) => ipcRenderer.on('job:progress', (_e, payload) => callback(payload)),
  onResult: (callback) => ipcRenderer.on('job:result', (_e, payload) => callback(payload)),
  onDone: (callback) => ipcRenderer.on('job:done', (_e, payload) => callback(payload))
});
