// ports/desktop/main.cjs v1.9.9 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-17T09:13:07+08:00
// desc: 按需返回可播放的本地文件批次并报告扫描进度。

const { app, nativeImage, BrowserWindow, ipcMain, dialog, protocol, Menu } = require('electron')
const fs = require('node:fs/promises')
const path = require('node:path')
const { pathToFileURL, fileURLToPath } = require('node:url')
const { Readable } = require('node:stream')
const { createReadStream } = require('node:fs')
const { createHash, randomUUID } = require('node:crypto')
const test = !app.isPackaged && !!process.env.PPLAYER_TEST_DIR
if (test) app.setPath('userData', process.env.PPLAYER_TEST_DIR)
const root = app.getPath('userData'),
  db = path.join(root, 'library.json')
let files = {},
  win,
  mini,
  state
let coverId = '',
  cover
/** Read only embedded artwork from imported audio and retain one thumbnail.
 * @param {string} id Imported track identifier.
 * @returns {Promise<void>} Published thumbnail when available. @throws None, malformed artwork falls back to the landscape.
 */
async function updateCover(id) {
  coverId = id
  cover = null
  if (!Object.hasOwn(files, id)) return
  try {
    const { parseFile } = await import('music-metadata')
    const pic = (await parseFile(files[id], { duration: false })).common.picture?.[0]
    if (coverId !== id || !pic || pic.data.length > 8388608) return
    const image = nativeImage.createFromBuffer(Buffer.from(pic.data))
    if (image.isEmpty()) return
    const { width, height } = image.getSize(),
      side = Math.min(width, height)
    cover = image
      .crop({
        x: Math.floor((width - side) / 2),
        y: Math.floor((height - side) / 2),
        width: side,
        height: side,
      })
      .resize({ width: 192, height: 192 })
      .toDataURL()
    mini?.webContents.send('event', { state, cover })
  } catch {
    /* An unreadable picture must not interrupt playback. */
  }
}
const media = new Map()
protocol.registerSchemesAsPrivileged([
  {
    scheme: 'ppmedia',
    privileges: { standard: true, secure: true, stream: true, supportFetchAPI: true, corsEnabled: true },
  },
])
/** Resolve user-selected paths without exposing arbitrary file access. @param {object} a Track descriptor. @returns {Promise<string>} Opaque playback URL. @throws Error on missing/disabled source. */
async function playable(a) {
  if (!Object.hasOwn(files, a.id)) throw Error('not imported')
  const url = pathToFileURL(files[a.id]).href
  const id = randomUUID()
  media.clear()
  media.set(id, { url })
  return 'ppmedia://audio/' + id
}
const extensions = ['mp3', 'm4a', 'aac', 'flac', 'ogg', 'opus', 'wav', 'aiff', 'webm', 'm4b', 'mp4', 'oga']
let importing
/** Open a local selection. @param {boolean} folder Choose folders. @returns {Promise<boolean>} Selection accepted. @throws Error on dialog failure. */
async function pick(folder) {
  const { filePaths } = test
    ? { filePaths: [folder ? path.join(root, 'fixture') : path.join(__dirname, 'track_one.wav')] }
    : await dialog.showOpenDialog(win, {
        properties: [folder ? 'openDirectory' : 'openFile', 'multiSelections'],
        filters: [{ name: 'Audio', extensions }],
      })
  importing = { todo: filePaths, pending: [], found: 0, skipped: 0, first: true }
  return !!filePaths.length
}
/** Enumerate ahead of the renderer and checkpoint a playable batch. @returns {Promise<object>} Progress and tracks. @throws Error on persistence failure. */
async function importNext() {
  const job = importing
  const { todo, pending } = job
  const deadline = Date.now() + 80
  for (let i = 0; todo.length && i < 512 && Date.now() < deadline; i++) {
    const file = todo.pop()
    try {
      const info = await fs.lstat(file)
      if (info.isDirectory()) {
        for (const name of await fs.readdir(file))
          if (!name.startsWith('.')) todo.push(path.join(file, name))
      } else if (info.isFile() && extensions.includes(path.extname(file).slice(1).toLowerCase())) {
        pending.push(file)
        job.found++
        if (job.first) break
      }
    } catch { job.skipped++ }
  }
  const tracks = []
  let dirty = false
  for (const file of pending.splice(0, 192)) {
    const id = createHash('sha256').update(file).digest('hex')
    if (files[id] !== file) dirty = true
    files[id] = file
    tracks.push({ id, title: path.basename(file, path.extname(file)), ext: path.extname(file).slice(1).toUpperCase() })
  }
  if (dirty) {
    await fs.writeFile(db + '.tmp', JSON.stringify(files), { mode: 0o600 })
    await fs.rename(db + '.tmp', db)
  }
  if (tracks.length) job.first = false
  return { tracks, found: job.found, skipped: job.skipped, scanning: !!todo.length, done: !todo.length && !pending.length }
}
/** Create an isolated player or floating controller. @param {boolean} small Mini view flag. @returns {BrowserWindow} New window. @throws Error if Electron cannot create a window. */
function windowFor(small) {
  const view = new BrowserWindow({
    width: small ? 510 : 1020,
    height: small ? 100 : 710,
    minWidth: small ? 360 : 350,
    minHeight: small ? 85 : 540,
    title: 'PPlayer',
    icon: path.join(__dirname, 'icon.png'),
    frame: !small,
    show: !test,
    alwaysOnTop: small,
    resizable: !small,
    transparent: small,
    backgroundColor: small ? '#00000000' : '#101116',
    webPreferences: {
      offscreen: test,
      preload: path.join(__dirname, 'preload.cjs'),
      sandbox: true,
      contextIsolation: true,
      nodeIntegration: false,
      backgroundThrottling: false,
    },
  })
  view.webContents.setWindowOpenHandler(() => ({ action: 'deny' }))
  view.webContents.on('will-navigate', (e) => e.preventDefault())
  if (small)
    view.webContents.on('did-finish-load', () => view.webContents.send('event', { state, cover }))
  view.loadFile(path.join(__dirname, small ? 'mini.html' : 'index.html'))
  return view
}
/** Route a bounded native action. @param {Electron.IpcMainInvokeEvent} event Caller. @param {string} key Action. @param {object} a Payload. @returns {Promise<unknown>} Action result. @throws Error for unsupported actions or unavailable files. */
async function invoke(event, key, a = {}) {
  if (event.sender === mini?.webContents) {
    if (key === 'control' && ['toggle', 'next', 'previous', 'rewind', 'forward'].includes(a.command))
      win.webContents.send('event', a)
    if (key === 'open') {
      win.restore()
      win.show()
      win.focus()
    }
    if (key === 'close') mini.close()
    return
  }
  if (event.sender !== win.webContents) throw Error('unknown window')
  switch (key) {
    case 'pick':
      return pick(a.folder)
    case 'importNext':
      return importNext()
    case 'closeImport':
      importing = null
      return true
    case 'source':
      return playable(a)
    case 'status':
      state = a
      if (coverId !== a.id) updateCover(a.id)
      mini?.webContents.send('event', { state, cover })
      return
    case 'widget':
      if (!mini) {
        mini = windowFor(true)
        mini.on('closed', () => {
          mini = null
        })
      }
      if (!test) mini.show()
      return
    default:
      throw Error('unsupported')
  }
}
if (!test && !app.requestSingleInstanceLock()) app.quit()
app.on('second-instance', () => {
  win?.restore()
  win?.show()
  win?.focus()
})
app.whenReady().then(async () => {
  Menu.setApplicationMenu(
    process.platform === 'darwin'
      ? Menu.buildFromTemplate([{ role: 'appMenu' }, { role: 'editMenu' }, { role: 'windowMenu' }])
      : null,
  )
  files = JSON.parse(await fs.readFile(db, 'utf8').catch(() => '{}'))
  protocol.handle('ppmedia', async (req) => {
    const m = media.get(new URL(req.url).pathname.slice(1))
    if (!m || !m.url.startsWith('file:')) return new Response(null, { status: 404 })
    const range = req.headers.get('Range')
    if (m.url.startsWith('file:')) {
      const file = fileURLToPath(m.url)
      const { size } = await fs.stat(file)
      const match = range?.match(/^bytes=(\d+)-(\d*)$/)
      const start = Number(match?.[1] || 0),
        end = Math.min(size - 1, Number(match?.[2] || size - 1))
      if (start > end) return new Response(null, { status: 416 })
      const headers = {
        'Access-Control-Allow-Origin': '*',
        'Accept-Ranges': 'bytes',
        'Content-Length': String(end - start + 1),
      }
      const types = {
        wav: 'audio/wav',
        mp3: 'audio/mpeg',
        m4a: 'audio/mp4',
        m4b: 'audio/mp4',
        flac: 'audio/flac',
        ogg: 'audio/ogg',
        opus: 'audio/ogg',
        aac: 'audio/aac',
        mp4: 'audio/mp4',
        webm: 'audio/webm',
      }
      const mime = types[path.extname(file).slice(1).toLowerCase()]
      if (mime) headers['Content-Type'] = mime
      if (match) headers['Content-Range'] = 'bytes ' + start + '-' + end + '/' + size
      return new Response(Readable.toWeb(createReadStream(file, { start, end })), {
        status: match ? 206 : 200,
        headers,
      })
    }
  })
  ipcMain.handle('call', invoke)
  win = windowFor(false)
  win.on('closed', () => app.quit())
  if (test)
    require('./smoke.cjs')(win, () => mini, app, { playable, invoke })
})
app.on('window-all-closed', () => app.quit())
