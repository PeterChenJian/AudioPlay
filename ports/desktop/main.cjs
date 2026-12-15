// ports/desktop/main.cjs v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T23:03:36+08:00
// desc: 随播放响应流写入独立临时文件，按书籍复用完整章节并使过期写入失效。

const { app, nativeImage, BrowserWindow, ipcMain, dialog, protocol, net, Menu } = require('electron')
const fs = require('node:fs/promises')
const path = require('node:path')
const { pathToFileURL, fileURLToPath } = require('node:url')
const { Readable } = require('node:stream')
const { createReadStream, existsSync, readdirSync, rmSync, renameSync } = require('node:fs')
const { createHash, randomUUID } = require('node:crypto')
const test = !app.isPackaged && !!process.env.PPLAYER_TEST_DIR
if (test) app.setPath('userData', process.env.PPLAYER_TEST_DIR)
const root = app.getPath('userData'),
  db = path.join(root, 'library.json'),
  cacheRoot = path.join(root, 'chapters')
let files = {},
  win,
  mini,
  state,
  online = false,
  pending = new Set(),
  downloads = new Map(),
  cooldown = 0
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
const recentRoot = path.join(root, 'listening')
const recent = new Map()
/**
 * Isolate playback files from manually saved chapters. Replacing a book invalidates late writers.
 * @param {string} book Numeric book key.
 * @param {string} [chapter] Keep only this chapter, or drop the entire book.
 * @returns {boolean} True for an existing complete temporary file. @throws Error on invalid identifiers.
 */
function selectRecent(book, chapter) {
  if (!/^[1-9]\d{0,9}$/.test(book)) throw Error('invalid book')
  if (chapter) cacheFile(chapter)
  const previous = recent.get(book)
  if (previous?.chapter === chapter && chapter) return existsSync(previous.file)
  recent.delete(book)
  const keep = chapter ? chapter + '.audio' : null
  try {
    for (const name of readdirSync(recentRoot))
      if (name.startsWith(book + '-') && name !== keep) rmSync(path.join(recentRoot, name), { force: true })
  } catch { /* Temporary storage is optional. */ }
  if (!chapter || !online) return false
  const file = path.join(recentRoot, keep)
  recent.set(book, { chapter, file, book })
  return existsSync(file)
}
/** Drop temporary playback files and cancel publication. @returns {void} @throws None. */
function clearRecent() {
  recent.clear()
  try {
    for (const name of readdirSync(recentRoot)) rmSync(path.join(recentRoot, name), { force: true })
  } catch { /* The system may have reclaimed this directory. */ }
}
/**
 * Copy a full stream as Chromium consumes it. Partial ranges are never exposed as finished files.
 * @param {Response} response Public audio response.
 * @param {object} owner Playback selection at request time.
 * @returns {ReadableStream} Original bytes with bounded, optional disk writes. @throws None on cache failure.
 */
function rememberResponse(response, owner) {
  const size = Number(response.headers.get('content-length'))
  const range = response.headers.get('content-range')
  const complete = response.status === 200 || (response.status === 206 && size > 0 && range === 'bytes 0-' + (size - 1) + '/' + size)
  if (!owner || !response.body || !complete || size > 268435456 || /text|json|html/.test(response.headers.get('content-type') || ''))
    return response.body
  const tmp = owner.file + '.' + randomUUID() + '.part'
  /** Check ownership before writing or renaming. @returns {boolean} Still current. @throws None. */
  const live = () => online && recent.get(owner.book) === owner && !existsSync(owner.file) && !existsSync(cacheFile(owner.chapter))
  /** Forward bytes even if disk writes fail. @yields {Uint8Array} Stream chunks. @throws Error on playback transport failure. */
  async function* copy() {
    let output, n = 0
    try {
      if (live()) output = await fs.open(tmp, 'wx', 0o600).catch(() => null)
      for await (const chunk of response.body) {
        n += chunk.length
        if (output && (n > 268435456 || !live() || !await output.writeFile(chunk).then(() => true, () => false))) {
          await output.close().catch(() => {})
          output = null
        }
        yield chunk
      }
      if (output && n >= 12 && (!size || n === size)) {
        await output.close().catch(() => {})
        output = null
        if (live()) try { renameSync(tmp, owner.file) } catch { /* Cache eviction is harmless. */ }
      }
    } finally {
      if (output) await output.close().catch(() => {})
      await fs.rm(tmp, { force: true }).catch(() => {})
    }
  }
  return Readable.toWeb(Readable.from(copy(), { objectMode: false }))
}
const media = new Map()
protocol.registerSchemesAsPrivileged([
  {
    scheme: 'ppmedia',
    privileges: { standard: true, secure: true, stream: true, supportFetchAPI: true, corsEnabled: true },
  },
])
/** Validate the chapter filename. @param {string} id Book and chapter. @returns {string} Private path. @throws Error on invalid identifiers. */
function cacheFile(id) {
  if (!/^[1-9]\d{0,9}-[1-9]\d{0,9}$/.test(id)) throw Error('invalid chapter')
  return path.join(cacheRoot, id + '.audio')
}
/** Admit public audio endpoints only. @param {string} input Resolved URL. @returns {string} HTTPS source. @throws Error for foreign sites. */
function source(input) {
  const u = new URL(input)
  if (
    u.protocol !== 'https:' ||
    u.port ||
    u.username ||
    u.password ||
    !/(^|\.)(ting55\.com|xmcdn\.com|wting\.info)$/.test(u.hostname)
  )
    throw Error('invalid audio')
  return u.href
}
/** Resolve user-selected paths without exposing arbitrary file access. @param {object} a Track descriptor. @returns {Promise<string>} Opaque playback URL. @throws Error on missing/disabled source. */
async function playable(a) {
  let url, owner
  const story = !!a.chapter
  if (story) {
    if (!online) throw Error('offline')
    const file = cacheFile(a.chapter)
    owner = recent.get(a.chapter.split('-')[0])
    if (owner?.chapter !== a.chapter) owner = null
    if (existsSync(file)) url = pathToFileURL(file).href
    else if (owner && existsSync(owner.file)) url = pathToFileURL(owner.file).href
    else url = source(a.url)
  } else {
    if (!Object.hasOwn(files, a.id)) throw Error('not imported')
    url = pathToFileURL(files[a.id]).href
  }
  const id = randomUUID()
  media.clear()
  media.set(id, { url, story, owner })
  return 'ppmedia://audio/' + id
}
/** Import individual files or recursively enumerate selected folders. @param {boolean} folder Select directories. @returns {Promise<object[]>} Stable references. @throws Error if library cannot be saved. */
async function pick(folder) {
  const ext = ['mp3', 'm4a', 'aac', 'flac', 'ogg', 'opus', 'wav', 'aiff', 'webm', 'm4b', 'mp4', 'oga']
  const { filePaths } = test
    ? { filePaths: [path.join(__dirname, 'track_one.wav')] }
    : await dialog.showOpenDialog(win, {
        properties: [folder ? 'openDirectory' : 'openFile', 'multiSelections'],
        filters: [{ name: 'Audio', extensions: ext }],
      })
  const found = [],
    todo = [...filePaths]
  while (todo.length) {
    const file = todo.pop(),
      info = await fs.lstat(file).catch(() => null)
    if (info?.isDirectory()) {
      for (const name of await fs.readdir(file).catch(() => []))
        if (!name.startsWith('.')) todo.push(path.join(file, name))
    } else if (info?.isFile() && ext.includes(path.extname(file).slice(1).toLowerCase())) {
      const id = createHash('sha256').update(file).digest('hex')
      files[id] = file
      found.push({
        id,
        title: path.basename(file, path.extname(file)),
        ext: path.extname(file).slice(1).toUpperCase(),
      })
    }
  }
  if (found.length) {
    await fs.writeFile(db + '.tmp', JSON.stringify(files), { mode: 0o600 })
    await fs.rename(db + '.tmp', db)
  }
  return found.sort((a, b) => a.title.localeCompare(b.title, undefined, { numeric: true }))
}
/** Request a public catalogue page or a free chapter. @param {object} a Allowed relative path and optional playback context. @returns {Promise<string>} Bounded UTF-8 response. @throws Error for denied or malformed requests. */
async function page(a) {
  if (
    !online ||
    !/^\/(?:$|(?:search\/[^/?#]+|tuijian|category\/\d+|paihang\/\d+|book\/\d+(?:-\d+)?)(?:\/page\/\d+)?$)/.test(
      a.path,
    ) ||
    a.path.includes('\\') ||
    a.path.includes('..')
  )
    throw Error('invalid path')
  if (Date.now() < cooldown) throw Error('online_cache_cooldown')
  const base = 'https://ting55.com',
    controller = new AbortController()
  pending.add(controller)
  try {
    const options = {
      redirect: 'error',
      signal: AbortSignal.any([controller.signal, AbortSignal.timeout(18000)]),
    }
    if (a.free) {
      const match = a.path.match(/^\/book\/(\d+)-(\d+)$/)
      if (!match) throw Error('invalid chapter')
      options.method = 'POST'
      options.headers = {
        'Content-Type': 'application/x-www-form-urlencoded',
        Origin: base,
        Referer: base + a.path,
        'X-Requested-With': 'XMLHttpRequest',
        xt: a.free.xt,
        l: a.free.l,
      }
      options.body = 'bookId=' + match[1] + '&isPay=0&page=' + match[2]
    }
    const r = await fetch(base + (a.free ? '/nlinka' : a.path), options)
    if (r.status === 429) {
      cooldown = Date.now() + Math.max(60, Number(r.headers.get('Retry-After')) || 60) * 1000
      throw Error('online_rate_limited')
    }
    if (!r.ok) throw Error(r.status === 403 ? 'online_forbidden' : 'online_unavailable')
    const chunks = []
    let size = 0
    for await (const part of r.body) {
      size += part.length
      if (size > 3000000) throw Error('oversize')
      chunks.push(part)
    }
    return Buffer.concat(chunks).toString('utf8')
  } finally {
    pending.delete(controller)
  }
}
/** Download one explicitly selected chapter atomically. @param {object} a Chapter and public URL. @returns {Promise<boolean>} Completed. @throws Error on cancellation, size limits or IO failure. */
async function download(a) {
  if (!online || downloads.size) throw Error('online_cache_busy')
  const file = cacheFile(a.chapter),
    tmp = file + '.partial',
    controller = new AbortController()
  downloads.set(a.chapter, controller)
  try {
    const r = await fetch(source(a.url), {
      redirect: 'error',
      signal: AbortSignal.any([controller.signal, AbortSignal.timeout(300000)]),
    })
    if (!r.ok || /text|json|html/.test(r.headers.get('content-type') || '')) throw Error('invalid audio')
    const handle = await fs.open(tmp, 'w', 0o600)
    let n = 0,
      last = 0
    try {
      for await (const chunk of r.body) {
        n += chunk.length
        if (n > 268435456) throw Error('online_cache_too_large')
        await handle.writeFile(chunk)
        if (Date.now() - last > 250) {
          last = Date.now()
          win?.webContents.send('event', {
            progress: n,
            total: Number(r.headers.get('content-length')),
            chapter: a.chapter,
          })
        }
      }
    } finally {
      await handle.close()
    }
    if (!n || !online || controller.signal.aborted) throw Error('cancel')
    await fs.rename(tmp, file)
    return true
  } finally {
    await fs.rm(tmp, { force: true })
    downloads.delete(a.chapter)
  }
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
    case 'online':
      online = a.enabled === true
      if (!online) {
        clearRecent()
        for (const c of [...downloads.values(), ...pending]) c.abort()
        for (const [id, m] of media) if (m.story) media.delete(id)
      }
      return
    case 'page':
      return page(a)
    case 'listening':
      if (!online) return false
      return selectRecent(a.chapter.split('-')[0], a.chapter)
    case 'forgetListening':
      return selectRecent(a.book)
    case 'source':
      return playable(a)
    case 'cache':
      return download(a)
    case 'cancel':
      downloads.get(a.chapter)?.abort()
      return
    case 'cached':
      return (await fs.readdir(cacheRoot))
        .filter((n) => /^\d+-\d+\.audio$/.test(n))
        .map((n) => n.slice(0, -6))
    case 'clear':
      selectRecent(a.book)
      if (!/^\d+$/.test(a.book)) throw Error('invalid book')
      for (const n of await fs.readdir(cacheRoot))
        if (n.startsWith(a.book + '-') && n.endsWith('.audio'))
          await fs.rm(cacheFile(n.slice(0, -6)), { force: true })
      return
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
  await fs.mkdir(cacheRoot, { recursive: true })
  await fs.mkdir(recentRoot, { recursive: true, mode: 0o700 }).catch(() => {})
  for (const name of await fs.readdir(recentRoot).catch(() => []))
    if (name.endsWith('.part')) await fs.rm(path.join(recentRoot, name), { force: true }).catch(() => {})
  files = JSON.parse(await fs.readFile(db, 'utf8').catch(() => '{}'))
  protocol.handle('ppmedia', async (req) => {
    const m = media.get(new URL(req.url).pathname.slice(1))
    if (!m || (m.story && !online)) return new Response(null, { status: 404 })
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
    const r = await (test ? global.fetch : net.fetch)(m.url, {
      headers: range ? { Range: range } : {},
      redirect: 'error',
      signal: req.signal,
    })
    const headers = new Headers(r.headers)
    headers.set('Access-Control-Allow-Origin', '*')
    return new Response(rememberResponse(r, m.owner), { status: r.status, headers })
  })
  ipcMain.handle('call', invoke)
  win = windowFor(false)
  win.on('closed', () => app.quit())
  if (test)
    require('./smoke.cjs')(win, () => mini, app, { source, cacheFile, page, playable, download, invoke })
})
app.on('window-all-closed', () => app.quit())
