// ports/desktop/preload.cjs v1.9.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T19:20:51+08:00
// desc: 在隔离上下文中为桌面播放器提供有限的本地操作接口。

const { contextBridge, ipcRenderer } = require('electron')
contextBridge.exposeInMainWorld('playerHost', {
  call: (action, payload) => ipcRenderer.invoke('call', action, payload),
  listen: (listener) => ipcRenderer.on('event', (_, message) => listener(message)),
})
