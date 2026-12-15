// ports/app/story.js v1.9.7 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-16T00:08:10+08:00
// desc: 推荐首页补充同页最新作品，分类和排行仅核验对应列表的原始书目。

let browse = { kind: 'queue' },
  epoch = 0,
  cached = new Set(),
  job = null
/** Fetch a public page. @param {string} path Site path. @param {object} free Optional chapter fields. @returns {Promise<string>} HTML or JSON. @throws Error for network failures. */
const page = (path, free) => host.call('page', { path, free })
/** Translate a public error. @param {Error} e Failure. @returns {string} Message. @throws None. */
const storyError = (e) => t(String(e).match(/online_[a-z_]+/)?.[0] || 'online_unavailable')
/** Read plain labels and public links without loading third-party documents. @param {string} html Response. @returns {Array} Links with chapter eligibility flags. @throws None. */
function links(html) {
  return Array.from(html.matchAll(/<a\b([^>]*)>([\s\S]*?)<\/a\s*>/gi), (m) => {
    const attrs = properties(m[1]),
      box = el('textarea')
    box.innerHTML = (attrs.title || m[2].replace(/<[^>]*>/g, '')).replaceAll('<', '&lt;')
    return { free: /(?:^|\s)f(?:\s|$)/.test(attrs.class || ''), href: (attrs.href || '').replace(/^https:\/\/ting55\.com\//, '/'), title: box.value.trim() }
  })
}
/** Parse quoted attributes. @param {string} s Tag contents. @returns {object} Attribute values. @throws None. */
const properties = (s) =>
  Object.fromEntries(
    Array.from(s.matchAll(/([\w:-]+)\s*=\s*(["'])(.*?)\2/g), (m) => [m[1].toLowerCase(), m[3]]),
  )
const freeDecisions = new Map()
let nextFreeCheck = 0
/**
 * Check the book-wide payment threshold without requesting audio or trusting a preview.
 * @param {object} entry Catalogue book.
 * @param {number} serial Navigation generation.
 * @returns {Promise<boolean>} True only for a matching free title.
 * @throws Error on transport or source access failure.
 */
async function freeBook(entry, serial) {
  const prior = freeDecisions.get(entry.book)
  if (prior && performance.now() - prior.time < 300000) return prior.free
  const pause = nextFreeCheck - performance.now()
  if (pause > 0) await new Promise((resolve) => setTimeout(resolve, pause))
  if (serial !== epoch || !db.consent) return false
  nextFreeCheck = performance.now() + 1000
  const body = await page(entry.path + '-1')
  if (serial !== epoch || !db.consent) return false
  const meta = Object.create(null)
  for (const match of body.matchAll(/<meta\b([^>]*)>/gi)) {
    const field = properties(match[1])
    meta[field.name] = field.content
  }
  if (meta._b !== entry.book || meta._cp !== '1' || !meta._p) return false
  const free = meta._p === '0'
  freeDecisions.set(entry.book, { free, time: performance.now() })
  if (freeDecisions.size > 256) freeDecisions.delete(freeDecisions.keys().next().value)
  return free
}
/**
 * Resolve a free chapter, stopping between requests if playback has been cancelled.
 * @param {object} track Selected chapter.
 * @param {number|null} request Playback generation, null for independent cache jobs.
 * @returns {Promise<string>} HTTPS URL. @throws Error on cancellation, denial or invalid source.
 */
async function resolveStory(track, request = null) {
  if (!db.consent) throw Error('online_unavailable')
  const path = '/book/' + track.chapter,
    serial = accessGeneration
  const meta = Object.create(null)
  for (const m of (await page(path)).matchAll(/<meta\b([^>]*)>/gi)) {
    const a = properties(m[1])
    meta[a.name] = a.content
  }
  if (request !== null && request !== generation) throw Error('cancelled')
  if (meta._b !== track.book || meta._cp !== String(track.number) || !meta._c || !meta._l)
    throw Error('online_changed')
  if (meta._p !== '0' || !db.consent || accessGeneration !== serial) throw Error('online_restricted')
  const result = JSON.parse(await page(path, { xt: meta._c, l: meta._l }))
  if (String(result.status) === '-1') throw Error('online_restricted')
  const raw = result.ourl && result.ourl !== 'null' ? result.ourl : result.url
  if (!raw || raw === 'null') throw Error('online_unavailable')
  const u = new URL(raw, 'https://ting55.com')
  if (
    !/^https?:$/.test(u.protocol) ||
    u.username ||
    u.password ||
    u.port ||
    !/(^|\.)(ting55\.com|xmcdn\.com|wting\.info)$/.test(u.hostname)
  )
    throw Error('online_unavailable')
  u.protocol = 'https:'
  return u.href
}
/** Load a free-only catalogue or validate every entry in a chapter list. @param {object} next Navigation state. @returns {Promise<void>} Renders results. @throws None, failures appear inline. */
async function visit(next) {
  const serial = ++epoch
  browse = next
  $('rows').scrollTop = 0
  if (['queue', 'cache'].includes(next.kind) || !db.consent) return renderList()
  next.items = []
  next.loading = true
  next.error = ''
  renderList()
  try {
    const path = next.path + (next.num > 1 ? '/page/' + next.num : '')
    const body = await page(path)
    if (!db.consent || serial !== epoch) return
    let main = body.split(/<(?:div|aside)\s+class=["']right\b/i)[0]
    if (next.kind === 'book') {
      main = main.match(/<div\s+class=["']plist["'][^>]*>([\s\S]*?)<\/div\s*>/i)?.[1]
      if (!main) throw Error('online_changed')
    }
    const items = links(main)
    if (path === '/tuijian') {
      const latest = body.slice(main.length).match(/<h3>\s*最新有声小说\s*<\/h3>\s*<ol>([\s\S]*?)<\/ol>/i)
      if (latest) items.unshift(...links(latest[1]).slice(0, 3))
    }
    const entries = new Map()
    next.more = false
    for (const a of items) {
      if (a.href === next.path + '/page/' + ((next.num || 1) + 1)) next.more = true
      if (next.kind === 'book') {
        const m = a.href.match(/^\/book\/(\d+)-([1-9]\d*)$/)
        if (!m || m[1] !== next.book) continue
        if (!a.free) {
          freeDecisions.delete(next.book)
          throw Error('online_restricted')
        }
        const chapter = m[1] + '-' + m[2]
        entries.set(chapter, {
          chapter,
          id: 'story:' + chapter,
          title: next.title,
          book: m[1],
          number: Number(m[2]),
        })
      } else {
        const m = a.href.match(next.kind === 'categories' ? /^\/category\/(\d+)$/ : /^\/book\/(\d+)$/)
        if (m && a.title && !entries.has(m[1]))
          entries.set(m[1], { book: m[1], path: a.href, title: a.title })
      }
    }
    if (next.kind === 'catalog') {
      next.partial = true
      for (const book of entries.values()) {
        const free = await freeBook(book, serial)
        if (serial !== epoch || !db.consent) return
        if (free) {
          next.items.push(book)
          renderList()
        }
      }
      next.partial = false
    } else next.items = [...entries.values()]
    if (next.kind === 'book') next.items.sort((a, b) => a.number - b.number)
  } catch (e) {
    next.partial = false
    next.error = storyError(e)
  } finally {
    next.loading = false
    if (serial === epoch) renderList()
  }
}
/** Add metadata to the queue without fetching audio. @param {Array} tracks Chapters. @returns {void} @throws DOMException if local storage is full. */
function join(tracks) {
  const ids = new Set(db.queue.map((x) => x.id))
  let n = 0
  for (const x of tracks)
    if (!ids.has(x.id)) {
      db.queue.push(x)
      ids.add(x.id)
      n++
    }
  if (n && db.list === 'book:0') switchList(storyList())
  save()
  renderList()
  return n
}
/** Cache a single chapter. @param {object} item Track. @returns {Promise<void>} Completion. @throws None, errors are shown in the cache view. */
async function cacheOne(item) {
  if (!db.consent || cached.has(item.chapter)) return
  if (job && (!job.paused || job.item.id !== item.id)) return notice(t('online_cache_busy'))
  const active = { item }
  job = active
  join([item])
  try {
    const url = await resolveStory(item)
    if (job !== active || !db.consent) return
    await host.call('cache', { chapter: item.chapter, url })
    db.cachedItems = { ...db.cachedItems, [item.chapter]: item }
    save()
    cached.add(item.chapter)
    if (job === active) job = null
  } catch (e) {
    if (job === active) {
      active.paused = true
      active.error = storyError(e)
      notice(active.error)
    }
  }
  renderList()
}
/** Cancel or pause the active manual download. @param {boolean} pause Keep a retry entry. @returns {Promise<void>} Completion. @throws Error if cancellation fails. */
async function cancelJob(pause) {
  if (!job) return
  const { item } = job
  job = pause ? { item, paused: true } : null
  await host.call('cancel', { chapter: item.chapter })
  renderList()
}
/** Gate every activation on explicit consent and stop all online work on opt-out. @returns {Promise<void>} Completion. @throws Error if native storage fails. */
async function consent() {
  const enable = !db.consent
  if (enable && !(await ask(t('terms_title'), t('terms_body'), 'terms'))) return
  ++epoch
  ++accessGeneration
  db.consent = enable
  browse = { kind: 'queue' }
  if (!enable) {
    freeDecisions.clear()
    if (db.list.startsWith('book:')) switchList(currentList().id)
    await cancelJob(false)
  }
  save()
  await host.call('online', { enabled: enable })
  cached = new Set(await host.call('cached'))
  if (enable) switchList(storyList())
  renderList()
}
/** Render local consent, catalogue browsing, playback queue and manual cache actions. @returns {void} @throws None. */
function storyView() {
  const tools = $('tools'),
    rows = $('rows'),
    foot = $('foot'),
    b = browse
  const labels = {
    zh: ['在线访问授权', '已关闭', '已开启', '开启后可搜索和收听恋听网的有声故事。开启前请阅读并同意使用条款。'],
    'zh-Hant': ['線上存取授權', '已關閉', '已開啟', '開啟後可搜尋和收聽戀聽網的有聲故事。開啟前請閱讀並同意使用條款。'],
    en: ['Online access', 'Off', 'On', 'Read and accept the terms to search and play stories from Ting55.'],
    ja: ['オンライン利用許可', 'オフ', 'オン', '利用規約に同意すると、Ting55 の作品を検索・再生できます。'],
    ko: ['온라인 접근 권한', '꺼짐', '켜짐', '약관에 동의하면 Ting55의 이야기를 검색하고 들을 수 있습니다.'],
    fr: ['Accès en ligne', 'Désactivé', 'Activé', 'Acceptez les conditions pour rechercher et écouter des récits sur Ting55.'],
    es: ['Acceso en línea', 'Desactivado', 'Activado', 'Acepta las condiciones para buscar y escuchar historias de Ting55.'],
  }
  const [title, off, on, hint] = labels[locale()] || labels.en
  const card = el('div', 'access-card')
  const sw = button(title, consent)
  sw.className = 'access-switch'
  sw.setAttribute('role', 'switch')
  sw.setAttribute('aria-checked', String(db.consent))
  const shield = el('span', 'access-icon')
  shield.innerHTML = '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true"><path d="M12 2 3.8 5.3V11Q4 18 12 22Q20 18 20.2 11V5.3Z"/><path d="m8.5 11.6 2.4 2.4 4.9-5"/></svg>'
  sw.replaceChildren(shield, el('strong', '', title), el('span', 'access-state', db.consent ? on : off), el('span', 'access-track'))
  card.append(sw)
  tools.append(card)
  if (!db.consent) {
    const details = el('div', 'access-details')
    const description = el('p', '', hint)
    description.id = 'access-hint'
    sw.setAttribute('aria-describedby', description.id)
    const terms = button(t('terms_title'), () => ask(t('terms_title'), t('terms_body'), 'info'))
    details.append(description, terms)
    card.append(details)
    return
  }
  const nav = el('div', 'bar'),
    search = el('div', 'bar'),
    q = el('input')
  q.placeholder = t('online_search_hint')
  q.value = b.query || ''
  const go = () => {
    if (q.value.trim())
      visit({
        kind: 'catalog',
        query: q.value.trim(),
        path: '/search/' + encodeURIComponent(q.value.trim()),
        num: 1,
      })
  }
  q.onkeydown = (e) => {
    if (e.key === 'Enter') go()
  }
  search.append(q, button(t('online_search'), go))
  for (const [key, kind, path] of [
    ['online_queue_short', 'queue'],
    ['online_recommended', 'catalog', '/tuijian'],
    ['online_categories', 'categories', '/'],
    ['online_cache_list', 'cache'],
  ]) {
    const btn = button(t(key), () => visit({ kind, path, num: 1 }))
    if (kind === b.kind) btn.className = 'accent'
    nav.append(btn)
  }
  tools.append(nav, search)
  if (b.parent)
    tools.append(
      button(
        t('back'),
        () => {
          if (b.parent.partial) return visit({ ...b.parent })
          ++epoch
          browse = b.parent
          renderList()
        },
        'back',
      ),
    )
  if (b.loading && !b.items?.length) return rows.append(el('p', '', t('online_loading')))
  if (b.loading) foot.append(el('span', '', t('online_loading')))
  if (b.error && b.items?.length)
    foot.append(el('span', '', b.error), button(t('online_retry'), () => visit(b)))
  if (b.error && !b.items?.length)
    return rows.append(
      el('p', '', b.error),
      button(t('online_retry'), () => visit(b)),
    )
  if (b.kind === 'cache' && job) {
    const line = el('div', 'bar')
    line.append(
      el(
        'span',
        '',
        titleOf(job.item) +
          ' · ' +
          (job.error || t(job.paused ? 'online_cache_paused' : 'online_cache_downloading')) +
          (job.percent || ''),
      ),
      button(t(job.paused ? 'online_cache_resume' : 'online_cache_pause'), () =>
        job.paused ? cacheOne(job.item) : cancelJob(true),
      ),
      button(t('cancel'), () => cancelJob(false)),
    )
    tools.append(line)
  }
  const items =
    b.kind === 'queue'
      ? queueOf(db.list)
      : b.kind === 'cache'
        ? [
            ...new Map(
              [...Object.values(db.cachedItems || {}), ...db.queue]
                .filter((x) => cached.has(x.chapter))
                .map((x) => [x.chapter, x]),
            ).values(),
          ]
        : b.items || []
  if (!items.length)
    rows.append(
      el(
        'p',
        '',
        t(
          b.kind === 'queue'
            ? 'online_empty_queue'
            : b.kind === 'cache'
              ? 'online_cache_list_empty'
              : 'online_empty_results',
        ),
      ),
    )
  if (b.kind === 'book' && items.length) {
    b.selected ??= new Set()
    const actions = el('div', 'bar')
    const add = button(t('online_add_selected') + ' · ' + b.selected.size, () => {
      const entries = items.filter((x) => b.selected.has(x.id))
      b.selected.clear()
      notice(t('online_added', join(entries)))
    })
    add.disabled = !b.selected.size
    actions.append(
      button(t('online_add_book') + ' · ' + items.length, () => notice(t('online_added', join(items)))),
      add,
    )
    tools.append(actions)
  }
  if (b.kind === 'queue' && items.length) {
    const books = new Map(db.queue.map((item) => ['book:' + item.book, item.title]))
    const picker = select([...books], db.list, (id) => switchList(id))
    picker.setAttribute('aria-label', t('online_queue_short'))
    const bookMenu = el('div', 'book-menu')
    bookMenu.append(picker, listPlayButton(db.list, books.get(db.list)))
    tools.append(bookMenu)
  }
  const cleared = new Set()
  items.forEach((item, i) => {
    if (item.chapter) {
      if (b.kind === 'cache' && !cleared.has(item.book)) {
        cleared.add(item.book)
        rows.append(
          button(t('online_cache_clear') + ' · ' + item.title, async () => {
            if (await ask(t('online_cache_clear'), t('online_cache_clear_confirm', item.title))) {
              if (job?.item.book === item.book) await cancelJob(false)
              await host.call('clear', { book: item.book })
              for (const saved of Object.values(db.cachedItems || {}))
                if (saved.book === item.book) delete db.cachedItems[saved.chapter]
              save()
              cached = new Set(await host.call('cached'))
              renderList()
            }
          }),
        )
      }
      const ready = cached.has(item.chapter)
      const r = row(
        titleOf(item),
        [
          t(ready ? 'online_cached' : 'online_not_cached'),
          db.played.includes(item.id) ? t('online_played') : '',
        ]
          .filter(Boolean)
          .join(' · '),
        () => {
          join([item])
          document.body.classList.remove('panel')
          load('book:' + item.book, item.id, true)
        },
        i,
        db.list === 'book:' + item.book && db.id === item.id,
      )
      if (b.kind === 'book') {
        const check = el('input')
        check.type = 'checkbox'
        check.checked = b.selected.has(item.id)
        check.setAttribute('aria-label', titleOf(item))
        check.onchange = () => {
          check.checked ? b.selected.add(item.id) : b.selected.delete(item.id)
          renderList()
        }
        r.replaceChild(check, r.firstChild)
      }
      if (!ready) r.append(button(t('online_cache_one'), () => cacheOne(item), 'download'))
      if (b.kind === 'book' && !db.queue.some((x) => x.id === item.id))
        r.append(button(t('online_add_chapters'), () => join([item]), 'add'))
      if (b.kind === 'queue' && items.findIndex((x) => x.book === item.book) === i)
        r.append(
          button(
            t('remove_from_list'),
            async () => {
              if (!(await ask(t('delete'), t('online_remove_book', item.title)))) return
              if (job?.item.book === item.book) await cancelJob(false)
              await host.call('forgetListening', { book: item.book }).catch(() => {})
              delete db.records['book:' + item.book]
              if (db.lastBook === 'book:' + item.book) delete db.lastBook
              db.queue = db.queue.filter((x) => x.book !== item.book)
              reconcile()
            },
            'remove',
          ),
        )
    } else if (b.kind === 'categories') {
      const r = row(
        item.title,
        '',
        () => visit({ kind: 'catalog', path: item.path, num: 1, parent: b }),
        i,
      )
      r.append(
        button(t('online_top'), () =>
          visit({ kind: 'catalog', path: '/paihang/' + item.book, num: 1, parent: b }),
        ),
      )
    } else row(item.title, '', () => visit({ ...item, kind: 'book', parent: b }), i)
  })
  if (b.kind === 'catalog') {
    const pages = el('div', 'bar')
    if (b.num > 1) pages.append(button(t('online_previous_page'), () => visit({ ...b, num: b.num - 1 })))
    pages.append(el('span', '', t('online_page', b.num)))
    if (b.more) pages.append(button(t('online_next_page'), () => visit({ ...b, num: b.num + 1 })))
    foot.prepend(pages)
  }
}
