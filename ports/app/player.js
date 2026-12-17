// ports/app/player.js v1.9.11 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-17T10:11:53+08:00
// desc: 在 Apple 关于页展示可离线阅读、切换语言的隐私政策。

const audio = $('audio'),
  repeatKeys = ['repeat_off', 'repeat_all', 'repeat_one', 'repeat_shuffle']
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
    if (b.id === 'toggle') continue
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
  if (phone) $('status').textContent = t('status_format', clock(position), clock(duration), t(repeatKeys[db.repeat]) + ' · ' + db.speed + '×')
  db.pos = position
  if (force || Date.now() - lastWrite > 1500) {
    lastWrite = Date.now()
    if (generation) checkpoint()
    save()
  }
}
/** Render the indexed phone title, media metadata and widget state. @returns {void} @throws None. */
function refresh() {
  const track = current(),
    name = track ? titleOf(track) : t('empty_list_cannot_play'),
    list = queueOf(db.list)
  const album =
    listName(db.lists.find((l) => l.id === db.list))
  $('album').textContent = album + '   ·   ' + Math.max(0, list.indexOf(track) + 1) + ' / ' + list.length
  $('current').textContent = phone && track ? t('track_index_format', list.indexOf(track) + 1, list.length, name) : name
  $('current').title = name
  $('status').textContent = t(repeatKeys[db.repeat]) + ' · ' + db.speed + '×'
  $('loop').className = db.repeat === 0 ? '' : db.repeat === 2 ? 'active one' : 'active'
  const loading = wanted && !playing
  const label = loading ? 'play_loading' : playing ? 'pause' : 'play'
  if ($('toggle').dataset.state !== label) {
    $('toggle').dataset.state = label
    $('toggle').innerHTML = icon(loading ? 'loading' : label)
  }
  $('toggle').title = t(label)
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
    loading,
    eq: db.eq,
    id: track?.id || '',
    labels: ['previous', 'rewind_five', label, 'forward_five', 'next'].map((k) =>
      t(k),
    ),
  })
  if (!apple && 'mediaSession' in navigator) {
    navigator.mediaSession.metadata = new MediaMetadata({ title: name, artist: album })
    navigator.mediaSession.playbackState = playing ? 'playing' : 'paused'
  }
  progress()
}
/**
 * Keep a pending play request during buffering while suspending the disc and spectrum.
 * @param {boolean} active Actual playback. @param {boolean} requested Play or resume requested.
 * @returns {void} No change on duplicate events. @throws DOMException if local storage is full.
 */
function stateChanged(active, requested = active) {
  if (playing === active && wanted === requested) return
  if (playing && !active) {
    pauseAt = performance.now()
    falling = [...levels]
  }
  playing = active
  wanted = requested
  progress(true)
  refresh()
}
/** Cancel a pending source or buffered stream and invalidate all late callbacks.
 * @returns {void} Keeps the last usable cursor. @throws DOMException if local storage is full.
 */
function cancelLoading() {
  ++generation
  if (!apple && ready) position = audio.currentTime
  ready = false
  if (apple) host.call('stop').catch(() => {})
  else {
    audio.pause()
    audio.removeAttribute('src')
    audio.load()
  }
  stateChanged(false)
}
/** Reset failed playback for a retry. @param {string} message Localized reason.
 * @returns {void} Failure is shown inline. @throws DOMException if storage is full.
 */
function playbackFailed(message) {
  ready = false
  stateChanged(false)
  notice(message)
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
/**
 * Record the live source only while its list and track still exist.
 * @returns {void} No write for removed entries. @throws None.
 */
function checkpoint() {
  if (!current()) return
  db.records[db.list] = { id: db.id, pos: position, duration, playing: wanted, repeat: db.repeat, speed: db.speed }
}
/**
 * Switch by list identity and validate the saved track against the current order.
 * @param {string} id Local playlist key.
 * @param {boolean} force Rebuild even the current queue.
 * @param {boolean} playNow Explicitly resume even if the playlist was paused.
 * @returns {Promise<void>} Source selection completed. @throws DOMException if local storage is full.
 */
async function switchList(id, force = false, playNow = false) {
  if (id === db.list && !force) {
    if (playNow && !wanted && current()) command('toggle')
    return
  }
  const tracks = queueOf(id), saved = db.records[id]
  const valid = saved && tracks.some((x) => x.id === saved.id)
  await load(id, valid ? saved.id : tracks[0]?.id, playNow || !!(valid && saved.playing), valid ? saved.pos : 0)
}
/**
 * Snapshot before stopping, then replace the selection synchronously so rapid taps cannot cross queues.
 * @param {string} list Queue id. @param {string} id Track id. @param {boolean} autoplay Playback intent.
 * @param {number} at Saved seconds. @returns {Promise<void>} Source attached. @throws DOMException if storage is full.
 */
async function load(list, id, autoplay, at) {
  const gen = ++generation
  if (list !== db.list) {
    if (!apple && ready) position = audio.currentTime
    checkpoint()
  }
  const saved = db.records[list]
  at ??= list !== db.list && saved?.id === id ? saved.pos : 0
  ready = false
  const stopped = apple ? host.call('stop').catch(() => {}) : null
  if (!apple) {
    audio.pause()
    audio.removeAttribute('src')
    audio.load()
  }
  if (playing) {
    pauseAt = performance.now()
    falling = [...levels]
  }
  playing = false
  if (list !== db.list) {
    db.repeat = saved?.repeat ?? 0
    db.speed = saved?.speed ?? 1
  }
  wanted = Boolean(autoplay && id)
  db.list = list
  db.id = id
  duration = saved && saved.id === id ? saved.duration || 0 : 0
  position = at
  nativeLevels = null
  progress(true)
  refresh()
  renderList()
  if (apple) await stopped
  if (gen !== generation) return
  const track = current()
  if (!track) return
  try {
    const args = {
      id: track.id,
      demo: track.demo,
      title: titleOf(track),
      gen,
      at,
      speed: db.speed,
      autoplay,
    }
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
        audio.playbackRate = db.speed
        if (position > 0) audio.currentTime = Math.min(position, duration || position)
        progress()
        if (wanted) start()
      }
      audio.load()
    }
  } catch (e) {
    if (gen === generation) playbackFailed(t('err_undecodable'))
  }
}
/** Start the current audio engine. @returns {Promise<void>} Playback attempted. @throws None, player errors are displayed. */
async function start() {
  const gen = generation
  stateChanged(false, true)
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
    if (gen === generation && wanted) await audio.play()
  } catch (e) {
    if (gen === generation && wanted) playbackFailed(t('err_undecodable'))
  }
}
/** Clamp a relative or absolute seek to the track. @param {number} to Seconds. @returns {void} @throws None. */
function seek(to) {
  if (!duration) return
  position = Math.min(duration, Math.max(0, to))
  if (ready && apple) host.call('seek', { position })
  else if (ready) audio.currentTime = position
  progress(true)
}
/** Advance in the originating list, respecting repeat mode. @param {number} delta Signed offset. @param {boolean} auto Natural completion. @returns {void} @throws None. */
function step(delta, auto = false) {
  const tracks = queueOf(db.list),
    i = tracks.findIndex((x) => x.id === db.id)
  if (!tracks.length) return
  let n = auto && db.repeat === 2 ? i : i + delta
  if (db.repeat === 3 && delta > 0 && tracks.length > 1) n = i + 1 + Math.floor(Math.random() * (tracks.length - 1))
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
    if (wanted && !playing) return cancelLoading()
    if (playing) {
      if (!apple) position = audio.currentTime
      stateChanged(false)
      if (apple) host.call('pause')
      else audio.pause()
    } else if (!ready) load(db.list, db.id, true, position)
    else start()
  } else if (key === 'forward' || key === 'rewind') seek(position + (key === 'forward' ? 5 : -5))
  else if (key === 'next' || key === 'previous') step(key === 'next' ? 1 : -1)
  else if (key === 'loop') {
    db.repeat = (db.repeat + 1) % 4
    progress(true)
    refresh()
  } else if (key === 'queue') {
    if (overlay()) return panel('local')
    document.body.classList.toggle('collapsed')
  }
}
/** Apply native events to the still-current generation. @param {object} e Host event. @returns {void} @throws None. */
function nativeEvent(e) {
  if (e.command === 'play' || e.command === 'pause') {
    if ((e.command === 'play') !== wanted) command('toggle')
    return
  }
  if (e.command) return command(e.command)
  if (e.gen !== generation) return
  if (e.ended) return step(1, true)
  if (e.error) return playbackFailed(t('err_undecodable'))
  if (e.levels) {
    nativeLevels = e.levels
    return
  }
  duration = e.duration || duration
  if (Number.isFinite(e.position)) position = e.position
  stateChanged(!!e.playing, !!e.wanted || !!e.playing)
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

/** Attach an offline policy reader to the Apple About dialog.
 * @returns {void} @throws None.
 */
function attachPrivacyPolicy() {
  const modal = $('modal'), title = modal.querySelector('h2'), content = $('content')
  const footer = modal.querySelector('footer')
  const labels = { en: 'Privacy Policy', zh: '隐私政策', 'zh-Hant': '隱私權政策',
    es: 'Privacidad', fr: 'Confidentialité', ko: '개인정보 처리방침', ja: 'プライバシー' }
  let language = locale().startsWith('zh') ? 'zh' : 'en'
  const policy = button(labels[locale()] || labels.en, () => {
    title.textContent = labels[language]
    content.replaceChildren()
    for (const block of CONFIG.privacy[language].split(/\n\n+/)) {
      const heading = block.startsWith('### ')
      const node = el(heading ? 'h3' : 'p', '', heading ? block.slice(4) : block)
      node.lang = language === 'zh' ? 'zh-Hans' : 'en'
      content.append(node)
    }
    content.scrollTop = 0
    language = language === 'zh' ? 'en' : 'zh'
    policy.textContent = policy.title = language === 'zh' ? '简体中文' : 'English'
    policy.setAttribute('aria-label', policy.title)
  })
  policy.id = 'privacyPolicy'
  footer.prepend(policy)
}

/** Bind the device layout, privacy reader, work identity and playback controls. @returns {Promise<void>} Ready. @throws Error if native host is unavailable. */
async function boot() {
  if (window.pplayerDevice === 'phone') usePhoneLayout()
  host.listen(nativeEvent)
  if (current() && !db.records[db.list]) checkpoint()
  if (!current()) {
    db.list = currentList().id
    db.id = currentList().tracks[0]?.id
    db.repeat = 0
    db.speed = 1
    position = 0
  }
  db.view = db.list
  const saved = db.records[db.list]
  db.repeat = saved?.repeat ?? db.repeat
  db.speed = saved?.speed ?? db.speed
  const status = $('status')
  status.setAttribute('role', 'button')
  status.tabIndex = 0
  status.style.cursor = 'pointer'
  status.onclick = () => {
    db.speed = db.speed >= 2 ? 0.5 : db.speed + 0.25
    if (apple) host.call('speed', { speed: db.speed })
    else audio.playbackRate = db.speed
    progress(true)
    refresh()
  }
  status.onkeydown = (e) => {
    if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); status.click() }
  }
  translate()
  for (const key of ['toggle', 'previous', 'next', 'forward', 'rewind', 'loop', 'queue'])
    $(key).onclick = () => command(key)
  $('progress').oninput = (e) => seek(Number(e.target.value))
  $('panel').onclick = () => panel('local')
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
    if (phone && !picking) panel('local')
    else document.body.classList.remove('panel')
  }
  $('lang').onchange = (e) => {
    db.lang = e.target.value
    save()
    translate()
  }
  $('mini').onclick = () => host.call('widget', { hint: widgetTips[locale()] || widgetTips.en })
  $('about').onclick = () => {
    if ($('modal').open) return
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
        '',
        t('about_work_id') + ' · ' + info.workId,
        t('about_source_hash') + ' · ' + info.sourceSha256.slice(0, 16),
      ].join('\n'),
      'info',
    )
    if (window.pplayerDevice) attachPrivacyPolicy()
  }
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
    audio.onplaying = () => { if (ready && wanted && !audio.paused) stateChanged(true) }
    audio.onwaiting = () => { if (ready && wanted && !audio.paused) stateChanged(false, true) }
    audio.onpause = () => {
      if (!ready || !audio.paused) return
      position = audio.currentTime
      stateChanged(false)
    }
    audio.onended = () => { if (ready && audio.ended) step(1, true) }
    audio.ontimeupdate = () => {
      if (ready) {
        position = audio.currentTime
        progress()
      }
    }
    audio.onerror = () => {
      if (audio.hasAttribute('src') && audio.error) {
        playbackFailed(t('err_undecodable'))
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
            if ((action === 'play' && wanted) || (action === 'pause' && !wanted)) return
            command(key)
          })
        } catch {}
      }
  }
  /** Flush the live cursor before background suspension. @returns {void} @throws DOMException if storage is full. */
  const flush = () => {
    if (!apple && ready) position = audio.currentTime
    progress(true)
  }
  window.addEventListener('pagehide', flush)
  document.addEventListener('visibilitychange', () => { if (document.hidden) flush() })
  await switchList(db.list, true)
  if (apple) await host.call('ready')
}
boot().catch((e) => {
  console.error(e)
  notice(t('err_undecodable'))
})
