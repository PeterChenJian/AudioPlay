// ports/app/player.js v1.9.3 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T20:55:46+08:00
// desc: 按设备安排控件，手机使用序号、剩余时间及两排播控，平板保留双栏。

const audio = $('audio'),
  repeatKeys = ['repeat_off', 'repeat_all', 'repeat_one']
let generation = 0,
  playing = false,
  ready = false,
  wanted = false,
  duration = 0,
  position = db.pos,
  ctx,
  fft,
  samples,
  lastWrite = 0
let levels = Array(18).fill(0),
  pauseAt = -1000,
  raf = 0,
  falling = []
/** Format durations. @param {number} n Seconds. @returns {string} Time. @throws None. */
const clock = (n) =>
  String(Math.floor(n / 60)).padStart(2, '0') + ':' + String(Math.floor(n % 60)).padStart(2, '0')
const info = CONFIG.info
/** Bind accessible labels and device-specific version and navigation text. @returns {void} @throws None. */
function translate() {
  document.documentElement.lang = locale()
  for (const b of document.querySelectorAll('[data-t]')) b.textContent = t(b.dataset.t)
  for (const b of document.querySelectorAll('[data-icon]')) {
    b.innerHTML = icon(b.dataset.icon)
    b.title = t(b.dataset.label)
    b.setAttribute('aria-label', b.title)
  }
  const langs = [
    ['', t('follow_system')],
    ['zh', '简体中文'],
    ['zh-Hant', '繁體中文'],
    ['en', 'English'],
    ['ja', '日本語'],
    ['ko', '한국어'],
    ['es', 'Español'],
    ['fr', 'Français'],
  ]
  $('lang').replaceChildren(...langs.map(([key, label]) => new Option(label, key)))
  $('lang').value = db.lang
  $('lang').title = t('language')
  $('about').textContent = phone ? t('version_footer', info.version) : 'v' + info.version
  if (phone) {
    $('close').textContent = t('back')
    $('local').textContent = t('online_local_tab')
    $('phone-heading').textContent = t('playlist')
  }
  refresh()
  renderList()
}
/** Show remaining time on phones and checkpoint playback. @param {boolean} force Persist immediately. @returns {void} @throws DOMException if storage is full. */
function progress(force = false) {
  $('progress').max = duration || 1
  $('progress').value = position
  $('progress').disabled = !duration
  $('elapsed').textContent = clock(position)
  $('length').textContent = phone ? '-' + clock(Math.max(0, duration - position)) : clock(duration)
  if (phone) $('status').textContent = t('status_format', clock(position), clock(duration), t(repeatKeys[db.repeat]))
  db.pos = position
  if (force || Date.now() - lastWrite > 1500) {
    lastWrite = Date.now()
    save()
  }
}
/** Render the indexed phone title, media metadata and widget state. @returns {void} @throws None. */
function refresh() {
  const track = current(),
    name = track ? titleOf(track) : t('empty_list_cannot_play'),
    list = queueOf(db.list)
  const album =
    db.list === 'online' ? t('online_stories') : listName(db.lists.find((l) => l.id === db.list))
  $('album').textContent = album + '   ·   ' + Math.max(0, list.indexOf(track) + 1) + ' / ' + list.length
  $('current').textContent = phone && track ? t('track_index_format', list.indexOf(track) + 1, list.length, name) : name
  $('current').title = name
  $('status').textContent = t(repeatKeys[db.repeat])
  $('loop').className = db.repeat === 0 ? '' : db.repeat === 2 ? 'active one' : 'active'
  $('toggle').innerHTML = icon(playing ? 'pause' : 'play')
  $('toggle').title = t(playing ? 'pause' : 'play')
  $('toggle').setAttribute('aria-label', $('toggle').title)
  document.body.classList.toggle('playing', playing)
  $('turntable').hidden = db.eq
  $('eq').hidden = !db.eq
  $('stage').setAttribute('aria-label', t(db.eq ? 'eq_page' : 'vinyl_page'))
  $('bars').className = db.eq ? 'active' : ''
  $('disc').className = db.eq ? '' : 'active'
  if (db.eq && !raf) raf = requestAnimationFrame(spectrum)
  host.call('status', {
    title: name,
    playing,
    eq: db.eq,
    id: track?.id || '',
    labels: ['previous', 'rewind_five', playing ? 'pause' : 'play', 'forward_five', 'next'].map((k) =>
      t(k),
    ),
  })
  if (!apple && 'mediaSession' in navigator) {
    navigator.mediaSession.metadata = new MediaMetadata({ title: name, artist: album })
    navigator.mediaSession.playbackState = playing ? 'playing' : 'paused'
  }
  progress()
}
/** Start and end a half-second linear fall without changing the last sampled frame. @param {boolean} value Actual playback state. @returns {void} @throws None. */
function stateChanged(value) {
  if (playing === value) return
  playing = value
  if (!value) {
    pauseAt = performance.now()
    falling = [...levels]
    progress(true)
  }
  refresh()
}
/** Render 18 bands of half-height segments, with a separate yellow treble band. @param {number} now Frame timestamp. @returns {void} @throws None. */
function spectrum(now) {
  raf = 0
  if (!db.eq) return
  const g = $('eq').getContext('2d')
  g.clearRect(0, 0, 840, 520)
  if (playing && fft) fft.getByteFrequencyData(samples)
  let start = 1
  const scale = Math.max(0, Math.min(1, 1 - (now - pauseAt) / 500))
  for (let i = 0; i < 18; i++) {
    const end = Math.max(start + 1, Math.round(511 ** ((i + 1) / 18)))
    let peak = 0
    if (samples) for (let k = start; k < end; k++) peak = Math.max(peak, samples[k])
    start = end
    if (playing) {
      const value = apple
        ? (nativeLevels?.[i] ??
          0.38 + 0.28 * Math.sin(now / 330 + i * 0.76) + 0.09 * Math.cos(now / 240 + i))
        : peak / 255
      levels[i] = Math.max(levels[i] - 0.7, Math.min(44, Math.max(1, value * 44)))
    }
    const count = Math.round(playing ? levels[i] : (falling[i] || 0) * scale)
    for (let j = 0; j < 44; j++) {
      g.fillStyle =
        j >= count ? '#1e3036' : i === 17 ? '#ffdc32' : 'rgb(' + Math.min(255, 10 * j) + ',232,250)'
      g.fillRect(i * 47, 390 - j * 8.6, 39, 6.45)
      if (j < 12) {
        g.globalAlpha = 0.22 * (1 - j / 12)
        g.fillRect(i * 47, 402 + j * 8.6, 39, 6.45)
        g.globalAlpha = 1
      }
    }
  }
  if (playing || scale > 0) raf = requestAnimationFrame(spectrum)
}
let nativeLevels = null
/** Load a track without autoplay on cold start. @param {string} list Queue id. @param {string} id Track id. @param {boolean} autoplay Playback intent. @param {number} at Saved seconds. @returns {Promise<void>} Source attached. @throws None, failures show a message. */
async function load(list, id, autoplay, at = 0) {
  const gen = ++generation
  ready = false
  wanted = autoplay
  duration = 0
  if (apple) {
    await host.call('stop').catch(() => {})
    if (gen !== generation) return
  } else {
    audio.pause()
    audio.removeAttribute('src')
    audio.load()
  }
  if (gen !== generation) return
  stateChanged(false)
  db.list = list
  db.id = id
  position = at
  nativeLevels = null
  progress(true)
  refresh()
  renderList()
  const track = current()
  if (!track || (track.chapter && (!db.consent || (!autoplay && !cached.has(track.chapter))))) return
  try {
    const args = {
      id: track.id,
      demo: track.demo,
      chapter: track.chapter,
      title: titleOf(track),
      gen,
      at,
      autoplay,
    }
    if (track.chapter && !cached.has(track.chapter)) args.url = await resolveStory(track)
    if (gen !== generation) return
    if (apple) {
      await host.call('load', JSON.parse(JSON.stringify(args)))
      if (gen === generation) ready = true
    } else {
      const url = track.demo ? 'track_' + track.demo + '.wav' : await host.call('source', args)
      if (gen !== generation) return
      if (track.demo) audio.removeAttribute('crossorigin')
      else audio.crossOrigin = 'anonymous'
      audio.src = url
      audio.onloadedmetadata = () => {
        if (gen !== generation) return
        ready = true
        duration = Number.isFinite(audio.duration) ? audio.duration : 0
        if (at > 0) audio.currentTime = Math.min(at, duration || at)
        progress()
        if (wanted) start()
      }
      audio.load()
    }
  } catch (e) {
    if (gen === generation) {
      wanted = false
      notice(storyError(e))
    }
  }
}
/** Start the current audio engine. @returns {Promise<void>} Playback attempted. @throws None, player errors are displayed. */
async function start() {
  try {
    if (apple) return await host.call('play')
    if (!ctx) {
      ctx = new AudioContext()
      fft = ctx.createAnalyser()
      fft.fftSize = 1024
      samples = new Uint8Array(fft.frequencyBinCount)
      ctx.createMediaElementSource(audio).connect(fft)
      fft.connect(ctx.destination)
    }
    await ctx.resume()
    await audio.play()
  } catch (e) {
    if (e.name !== 'AbortError') notice(t('err_undecodable'))
  }
}
/** Clamp a relative or absolute seek to the track. @param {number} to Seconds. @returns {void} @throws None. */
function seek(to) {
  if (!duration) return
  position = Math.min(duration, Math.max(0, to))
  if (apple) host.call('seek', { position })
  else audio.currentTime = position
  progress(true)
}
/** Advance in the originating list, respecting repeat mode. @param {number} delta Signed offset. @param {boolean} auto Natural completion. @returns {void} @throws None. */
function step(delta, auto = false) {
  const tracks = queueOf(db.list),
    i = tracks.findIndex((x) => x.id === db.id)
  if (!tracks.length) return
  if (auto && tracks[i]?.chapter && !db.played.includes(db.id)) db.played.push(db.id)
  let n = auto && db.repeat === 2 ? i : i + delta
  if (n >= tracks.length && auto && !db.repeat) {
    load(db.list, db.id, false)
    return
  }
  n = (n + tracks.length) % tracks.length
  load(db.list, tracks[n].id, true)
}
/** Dispatch playback actions or toggle the desktop sidebar without rebuilding it. @param {string} key Action. @returns {void} @throws None. */
function command(key) {
  if (key === 'toggle') {
    if (!current()) return panel('local')
    if (playing) {
      wanted = false
      if (apple) host.call('pause')
      else audio.pause()
    } else if (!ready) load(db.list, db.id, true, position)
    else start()
  } else if (key === 'forward' || key === 'rewind') seek(position + (key === 'forward' ? 5 : -5))
  else if (key === 'next' || key === 'previous') step(key === 'next' ? 1 : -1)
  else if (key === 'loop') {
    db.repeat = (db.repeat + 1) % 3
    save()
    refresh()
  } else if (key === 'queue') {
    if (overlay()) return panel(db.list === 'online' ? 'stories' : 'local')
    document.body.classList.toggle('collapsed')
  }
}
/** Apply native events to the still-current generation. @param {object} e Host event. @returns {void} @throws None. */
function nativeEvent(e) {
  if (e.command) return command(e.command)
  if (e.chapter && job?.item.chapter === e.chapter) {
    job.percent = e.total ? ' ' + Math.floor((e.progress * 100) / e.total) + '%' : ''
    if (tab === 'stories' && browse.kind === 'cache') renderList()
    return
  }
  if (e.gen !== generation) return
  if (e.ended) return step(1, true)
  if (e.error) {
    ready = false
    stateChanged(false)
    return notice(t('err_undecodable'))
  }
  if (e.levels) {
    nativeLevels = e.levels
    return
  }
  duration = e.duration || 0
  position = e.position || 0
  stateChanged(!!e.playing)
  progress()
}
/**
 * Arrange the existing controls like the native Android handset without duplicating playback state.
 * @returns {void} Uses the same input elements and listeners. @throws None.
 */
function usePhoneLayout() {
  phone = true
  document.body.classList.add('phone')
  document.body.classList.remove('collapsed', 'panel')
  const heading = el('div', 'phone-heading')
  const title = el('b')
  title.id = 'phone-heading'
  heading.append(title, $('lang'), $('close'))
  $('library').prepend(heading)
  const base = el('div', 'phone-base')
  const seekRow = el('div', 'phone-seek')
  seekRow.append($('elapsed'), $('progress'), $('length'))
  const bottom = el('div', 'phone-bottom')
  bottom.append($('rewind'), $('about'), $('forward'))
  base.append($('current'), $('status'), seekRow, document.querySelector('.controls'), bottom)
  document.querySelector('.deck').append(base)
}

/** Select the device layout before restoring playback and binding navigation. @returns {Promise<void>} Ready. @throws Error if native host is unavailable. */
async function boot() {
  if (window.pplayerDevice === 'phone') usePhoneLayout()
  host.listen(nativeEvent)
  await host.call('online', { enabled: db.consent })
  cached = new Set(await host.call('cached'))
  if (!db.consent && db.list === 'online') {
    position = 0
    db.list = currentList().id
    db.id = currentList().tracks[0]?.id
    db.pos = 0
  }
  translate()
  for (const key of ['toggle', 'previous', 'next', 'forward', 'rewind', 'loop', 'queue'])
    $(key).onclick = () => command(key)
  $('progress').oninput = (e) => seek(Number(e.target.value))
  $('local').onclick = () => panel('local')
  $('stories').onclick = () => panel('stories')
  $('panel').onclick = () => panel(tab)
  const narrow = compact
  /** Sync the list button with the visible panel. @returns {void} @throws None. */
  const syncPanel = () => {
    const classes = document.body.classList
    $('queue').setAttribute('aria-expanded', String(overlay() ? classes.contains('panel') : !classes.contains('collapsed')))
  }
  narrow.addEventListener('change', syncPanel)
  new MutationObserver(syncPanel).observe(document.body, { attributes: true, attributeFilter: ['class'] })
  syncPanel()
  $('close').onclick = () => {
    if (phone && tab === 'local' && !picking) panel('local')
    else document.body.classList.remove('panel')
  }
  $('lang').onchange = (e) => {
    db.lang = e.target.value
    save()
    translate()
  }
  $('mini').onclick = () => host.call('widget', { hint: widgetTips[locale()] || widgetTips.en })
  $('about').onclick = () =>
    ask(
      t('about_title'),
      [
        t('brand_full'),
        t('slogan'),
        '',
        t('about_author', info.author),
        t('about_description', info.description),
        t('about_version', info.version),
        t('about_updated', info.updated.slice(0, 10)),
        t('about_copyright', info.copyright),
        t('about_email'),
      ].join('\n'),
      'info',
    )
  const view = (value) => {
    db.eq = value
    save()
    refresh()
  }
  $('disc').onclick = () => view(false)
  $('bars').onclick = () => view(true)
  let x
  $('stage').onpointerdown = (e) => {
    x = e.clientX
    $('stage').setPointerCapture(e.pointerId)
  }
  $('stage').onpointerup = (e) => {
    if (x != null) view(Math.abs(x - e.clientX) < 20 ? !db.eq : x > e.clientX)
    x = null
  }
  $('stage').onkeydown = (e) => {
    if (e.key === 'Enter') view(!db.eq)
  }
  document.onkeydown = (e) => {
    if ($('modal').open || /INPUT|SELECT|BUTTON/.test(e.target.tagName)) return
    const key = { Space: 'toggle', ArrowLeft: 'rewind', ArrowRight: 'forward' }[e.code]
    if (key) {
      e.preventDefault()
      command(key)
    }
  }
  if (!apple) {
    audio.onplaying = () => stateChanged(true)
    audio.onpause = () => stateChanged(false)
    audio.onended = () => step(1, true)
    audio.ontimeupdate = () => {
      if (ready) {
        position = audio.currentTime
        progress()
      }
    }
    audio.onerror = () => {
      if (audio.hasAttribute('src')) {
        ready = false
        stateChanged(false)
        notice(t('err_undecodable'))
      }
    }
    if ('mediaSession' in navigator)
      for (const [action, key] of Object.entries({
        play: 'toggle',
        pause: 'toggle',
        nexttrack: 'next',
        previoustrack: 'previous',
        seekforward: 'forward',
        seekbackward: 'rewind',
      })) {
        try {
          navigator.mediaSession.setActionHandler(action, () => {
            if ((action === 'play' && playing) || (action === 'pause' && !playing)) return
            command(key)
          })
        } catch {}
      }
  }
  window.addEventListener('pagehide', () => progress(true))
  await load(db.list, db.id, false, db.pos)
  if (apple) await host.call('ready')
}
boot().catch((e) => {
  console.error(e)
  notice(t('err_undecodable'))
})
