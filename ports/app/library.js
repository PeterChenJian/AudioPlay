// ports/app/library.js v1.9.5 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T22:54:27+08:00
// desc: 列表卡片和桌面选择框提供独立续播按钮，进入播放器时收起侧栏。

/** Resolve a UI element. @param {string} id DOM id. @returns {HTMLElement|null} Element. @throws None. */
const $ = (id) => document.getElementById(id)
const compact = matchMedia('(max-width: 679px)')
let phone = false
let picking = true
/** Determine whether the playlist overlays playback. @returns {boolean} Overlay state. @throws None. */
const overlay = () => phone || compact.matches
const apple = window.webkit?.messageHandlers?.player
const host = window.playerHost || {
  call: (action, data = {}) => apple.postMessage(JSON.parse(JSON.stringify({ action, data }))),
  listen: (f) => (window.nativeEvent = f),
}
const demo = ['one', 'two', 'three'].map((n, i) => ({ id: 'demo_' + n, demo: n, date: i }))
const widgetTips = {
  en: 'Touch and hold the Home Screen, choose Edit, then Add Widget and search for PPlayer.',
  zh: '长按主屏幕空白处，点「编辑」和「添加小组件」，搜索 PPlayer。',
  'zh-Hant': '長按主畫面，點「編輯」和「加入小工具」，搜尋 PPlayer。',
  ko: '홈 화면을 길게 누르고 편집에서 위젯 추가를 선택한 후 PPlayer를 검색하세요.',
  ja: 'ホーム画面を長押しし、編集からウィジェットを追加して PPlayer を検索します。',
  es: 'Mantén pulsada la pantalla de inicio, elige Editar y Añadir widget y busca PPlayer.',
  fr: 'Appuyez longuement sur l’écran d’accueil, choisissez Modifier puis Ajouter un widget et cherchez PPlayer.',
}
const initial = {
  lists: [{ id: 'demo', tracks: demo }],
  view: 'demo',
  list: 'demo',
  id: 'demo_one',
  pos: 0,
  repeat: 0,
  lang: '',
  eq: false,
  consent: false,
  queue: [],
  played: [],
  records: {},
  speed: 1,
}
const db = { ...initial, ...JSON.parse(localStorage.getItem('player') || '{}') }
let accessGeneration = 0
let tab = 'local',
  toastTimer,
  selected = new Set(),
  editing = false
/** Persist settings and the playback cursor. @returns {void} @throws DOMException if local storage is full. */
function save() {
  localStorage.setItem('player', JSON.stringify(db))
}
/** Resolve locale including traditional Chinese regions. @returns {string} Locale key. @throws None. */
function locale() {
  const l = db.lang || navigator.language
  if (l.startsWith('zh')) return /TW|HK|MO|Hant/i.test(l) ? 'zh-Hant' : 'zh'
  return l.split('-')[0]
}
/** Format a shared Android string. @param {string} key Resource. @param {...any} args Substitutions. @returns {string} Localized text. @throws None. */
function t(key, ...args) {
  return (CONFIG.strings[locale()]?.[key] ?? CONFIG.strings.en[key] ?? key)
    .replace(/%(\d+)\$[ds]/g, (_, n) => args[n - 1] ?? '')
    .replaceAll('%%', '%')
}
/** Display a transient notice. @param {string} message Plain text. @returns {void} @throws None. */
function notice(message) {
  clearTimeout(toastTimer)
  $('toast').hidden = false
  $('toast').textContent = message
  toastTimer = setTimeout(() => ($('toast').hidden = true), 3600)
}
/** Create a DOM node without injecting markup. @param {string} tag Element type. @param {string} cls Class. @param {string} text Plain label. @returns {HTMLElement} Node. @throws DOMException for invalid tags. */
function el(tag, cls = '', text = '') {
  const e = document.createElement(tag)
  e.className = cls
  e.textContent = text
  return e
}
/** Create an accessible action. @param {string} label Label. @param {Function} fn Handler. @param {string} symbol Optional icon. @returns {HTMLButtonElement} Button. @throws None. */
function button(label, fn, symbol) {
  const b = el('button', '', label)
  if (symbol) b.innerHTML = icon(symbol)
  b.title = label
  b.setAttribute('aria-label', label)
  b.onclick = () =>
    Promise.resolve()
      .then(fn)
      .catch(() => notice(t('online_unavailable')))
  return b
}
/** Build a selection menu. @param {Array} entries Key and display text. @param {string} value Current key. @param {Function} change Callback. @returns {HTMLSelectElement} Selector. @throws None. */
function select(entries, value, change) {
  const e = el('select')
  for (const [id, title] of entries) e.add(new Option(title, id))
  e.value = value
  e.onchange = () => change(e.value)
  return e
}
/** Show a sheet and reset its scrollable body. @param {string} title Heading. @param {string} text Body. @param {string} type Sheet type. @param {string} value Initial text. @returns {Promise<string|boolean>} User choice. @throws DOMException if another sheet is active. */
function ask(title, text = '', type = 'confirm', value = '') {
  const modal = $('modal'),
    content = $('content'),
    footer = modal.querySelector('footer')
  if (modal.open) return Promise.resolve(false)
  modal.querySelector('h2').textContent = title
  content.replaceChildren(el('p', '', text))
  footer.replaceChildren()
  return new Promise((resolve) => {
    let result = false
    const input = el('input')
    const ok = button(t(type === 'terms' ? 'terms_enable' : 'ok'), () => {
      result = type === 'input' ? input.value.trim() : true
      if (result) modal.close()
    })
    if (type === 'info' && locale() === 'zh') {
      ok.textContent = ok.title = '知道了'
      ok.setAttribute('aria-label', ok.title)
    }
    ok.className = 'accent'
    if (type === 'input') {
      input.value = value
      input.placeholder = t('playlist_name_hint')
      input.maxLength = 120
      content.append(input)
      input.onkeydown = (e) => {
        if (e.key === 'Enter') ok.click()
      }
    }
    if (type === 'terms') {
      input.type = 'checkbox'
      const label = el('label', '', t('terms_accept'))
      label.prepend(input)
      content.append(label)
      ok.disabled = true
      input.onchange = () => (ok.disabled = !input.checked)
    }
    if (type !== 'info') footer.append(button(t('cancel'), () => modal.close()))
    footer.append(ok)
    modal.onclose = () => resolve(result)
    modal.showModal()
    content.scrollTop = 0
  })
}
/** Get the localized display title. @param {object} x Track. @returns {string} Title. @throws None. */
const titleOf = (x) =>
  x?.demo
    ? t(x.id)
    : x?.chapter
      ? t('online_track_title', x.title, x.number)
      : x?.title || t('unknown_track')
/** Resolve a list name. @param {object} l Playlist. @returns {string} Name. @throws None. */
const listName = (l) => l?.name || t('demo_name')
/** Read the selected local list. @returns {object} Playlist. @throws None. */
const currentList = () => db.lists.find((l) => l.id === db.view) || db.lists[0]
/** Look up tracks. @param {string} id Queue id. @returns {Array} Tracks. @throws None. */
const queueOf = (id) => id.startsWith('book:')
  ? db.queue.filter((x) => 'book:' + x.book === id)
  : db.lists.find((l) => l.id === id)?.tracks || []
/** Resolve the playing track. @returns {object|undefined} Track if present. @throws None. */
const current = () => queueOf(db.list).find((x) => x.id === db.id)
/** Add a track or search result row. @param {string} name Primary text. @param {string} info Supporting text. @param {Function} play Click. @param {number} index Position. @param {boolean} active Current status. @returns {HTMLElement} Appended row. @throws None. */
function row(name, info, play, index, active = false) {
  const r = el('div', 'row' + (active ? ' active' : '')),
    b = button(name, play)
  b.className = 'item'
  b.replaceChildren(el('span', 'name', name))
  if (info) b.append(el('small', '', info))
  r.append(el('span', 'num', active ? '▸' : String(index + 1).padStart(2, '0')), b)
  $('rows').append(r)
  return r
}
/** Import via the native picker and deduplicate by stable identifier. @param {boolean} folder Request a directory. @returns {Promise<void>} Completed. @throws Error on native picker failure. */
async function add(folder) {
  const list = currentList(),
    tracks = await host.call('pick', { folder })
  if (!tracks.length) return notice(t('add_failed'))
  const known = new Set(list.tracks.map((x) => x.id))
  let n = 0
  for (const x of tracks)
    if (!known.has(x.id)) {
      list.tracks.push({ ...x, date: Date.now() + n++ })
      known.add(x.id)
    }
  if (list.id === db.list && !current() && n) load(list.id, list.tracks[0].id, false)
  save()
  renderList()
  notice(t('added_format', n))
}
/** Reconcile a removed track without disrupting unrelated playback. @returns {void} @throws None. */
function reconcile() {
  if (!current()) {
    delete db.records[db.list]
    if (queueOf(db.list).length) load(db.list, queueOf(db.list)[0].id, false)
    else if (db.list.startsWith('book:')) switchList(storyList())
    else switchList(currentList().id, true)
  } else {
    save()
    renderList()
    refresh()
  }
}
/**
 * Create a separate play action for a local list or an authorized book.
 * @param {string} id Playlist key. @param {string} title Accessible playlist name.
 * @returns {HTMLButtonElement} Disabled when empty. @throws None.
 */
function listPlayButton(id, title) {
  const play = button(t('play') + ' · ' + title, () => {
    if (!queueOf(id).length || (id.startsWith('book:') && !db.consent)) return
    if (!id.startsWith('book:')) db.view = id
    editing = false
    selected.clear()
    document.body.classList.remove('panel')
    document.body.classList.toggle('collapsed', !overlay())
    return switchList(id, false, true)
  }, 'play')
  play.className = 'list-play'
  play.disabled = !queueOf(id).length
  return play
}
/** Present phone playlist cards before the track view and keep desktop tools inline. @returns {void} @throws None. */
function localView() {
  const l = currentList(),
    tools = $('tools'),
    foot = $('foot')
  const menu = el('div', 'library-menu'),
    actions = el('div', editing ? 'library-actions editing' : 'library-actions')
  menu.append(
    select(
      db.lists.map((l) => [l.id, listName(l)]),
      l.id,
      (id) => {
        db.view = id
        switchList(id)
        editing = false
        selected.clear()
        save()
        renderList()
      },
    ),
    button(
      t('new_playlist'),
      async () => {
        const name = await ask(t('new_playlist_dialog'), '', 'input')
        if (name) {
          db.view = crypto.randomUUID()
          db.lists.push({ id: db.view, name, tracks: [] })
          switchList(db.view)
          picking = false
          editing = false
          selected.clear()
          save()
          renderList()
        }
      },
      'add',
    ),
    button(t(editing ? 'done' : 'edit'), () => {
      editing = !editing
      selected.clear()
      renderList()
    }),
  )
  const [picker, create, edit] = menu.children
  if (phone && picking) {
    create.append(t('new_playlist'))
    create.className = 'phone-create'
    tools.append(create)
    db.lists.forEach((list, i) => {
      const entry = row(listName(list), t('playlist_tracks_format', list.tracks.length), () => {
        db.view = list.id
        switchList(list.id)
        editing = false
        selected.clear()
        picking = false
        save()
        renderList()
      }, i, list.id === db.list)
      entry.classList.add('playlist-card')
      entry.firstChild.textContent = Array.from(listName(list))[0]
      if (list.id === db.list) entry.append(el('span', '', '✓'))
      entry.append(listPlayButton(list.id, listName(list)))
    })
    return
  }
  picker.setAttribute('aria-label', t('playlist'))
  const listField = el('div', 'library-field')
  listField.innerHTML = icon('playlist')
  menu.prepend(listField)
  listField.append(picker)
  listField.after(listPlayButton(l.id, listName(l)))
  create.className = 'library-create'
  edit.insertAdjacentHTML('afterbegin', icon(editing ? 'close' : 'edit'))
  tools.append(menu, actions)
  if (editing) {
    actions.append(
      button(t('rename'), async () => {
        const s = await ask(t('rename_playlist_dialog'), '', 'input', listName(l))
        if (s) {
          l.name = s
          save()
          renderList()
          refresh()
        }
      }),
      button(t('delete_current'), async () => {
        if (db.lists.length === 1) return notice(t('cannot_delete_last'))
        if (await ask(t('delete'), t('confirm_delete_playlist', listName(l)))) {
          delete db.records[l.id]
          db.lists = db.lists.filter((x) => x !== l)
          db.view = db.lists[0].id
          editing = false
          reconcile()
        }
      }),
    )
    const bar = el('div', 'bar')
    bar.append(
      button(t('select_all'), () => {
        selected = new Set(selected.size === l.tracks.length ? [] : l.tracks.map((x) => x.id))
        renderList()
      }),
      button(t('remove_from_list') + ' · ' + selected.size, async () => {
        if (selected.size && (await ask(t('delete'), t('confirm_delete_tracks', selected.size)))) {
          l.tracks = l.tracks.filter((x) => !selected.has(x.id))
          selected.clear()
          editing = false
          reconcile()
        }
      }),
      button(t('done'), () => {
        editing = false
        renderList()
      }),
    )
    foot.append(bar)
  } else {
    const sort = select(
      ['sort', 'sort_name_asc', 'sort_name_desc', 'sort_date_asc', 'sort_date_desc'].map((k) => [
        k,
        t(k),
      ]),
      l.sort || 'sort',
      (key) => {
        if (key === 'sort') return
        l.sort = key
        l.tracks.sort(
          (a, b) =>
            (key.includes('name')
              ? titleOf(a).localeCompare(titleOf(b), undefined, { numeric: true })
              : a.date - b.date) * (key.endsWith('desc') ? -1 : 1),
        )
        save()
        renderList()
      },
    )
    const file = button(t('add_file'), () => add(false))
    const folder = button(t('add_folder'), () => add(true))
    file.insertAdjacentHTML('afterbegin', icon('file'))
    folder.insertAdjacentHTML('afterbegin', icon('folder'))
    const sortField = el('div', 'library-field')
    sortField.innerHTML = icon('sort')
    sort.setAttribute('aria-label', t('sort'))
    sort.title = sort.selectedOptions[0]?.textContent || t('sort')
    sortField.append(sort)
    actions.append(file, folder, sortField)
    foot.append(el('span', '', t('tracks_count_format', l.tracks.length)))
  }
  if (!l.tracks.length) $('rows').append(el('p', '', t('empty_playlist')))
  l.tracks.forEach((track, i) => {
    const change = () => {
      if (editing) {
        selected.has(track.id) ? selected.delete(track.id) : selected.add(track.id)
        renderList()
      } else {
        document.body.classList.remove('panel')
        load(l.id, track.id, true)
      }
    }
    const r = row(
      titleOf(track),
      track.demo ? t('builtin_source') : track.ext || '',
      change,
      i,
      db.list === l.id && db.id === track.id,
    )
    if (editing) {
      const check = el('input')
      check.type = 'checkbox'
      check.checked = selected.has(track.id)
      check.onchange = change
      r.append(check)
    }
  })
}
/** Rebuild the library preserving scroll position. @returns {void} @throws None. */
function renderList() {
  const pos = $('rows').scrollTop
  for (const id of ['tools', 'rows', 'foot']) $(id).replaceChildren()
  for (const id of ['local', 'stories']) $(id).classList.toggle('active', tab === id)
  if (tab === 'local') localView()
  else storyView()
  $('rows').scrollTop = pos
}
/** Open the phone picker or reveal the desktop sidebar. @param {string} next Section key. @returns {void} @throws None. */
function panel(next) {
  if (phone && next === 'local') picking = true
  tab = next
  if (next === 'local') switchList(currentList().id)
  else if (db.consent) switchList(storyList())
  document.body.classList.remove('collapsed')
  document.body.classList.toggle('panel', overlay())
  $('rows').scrollTop = 0
  renderList()
}
