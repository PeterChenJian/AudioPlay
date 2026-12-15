// ports/tests/smoke.cjs v1.9.7 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-16T00:08:10+08:00
// desc: 验证推荐补充书目同样需要免费标记，分类、排行及搜索不混入侧栏。

const fs = require('node:fs/promises')
const path = require('node:path')
const assert = require('node:assert/strict')
/** Wait for the renderer. @param {number} n Milliseconds. @returns {Promise<void>} Timer. @throws None. */
const delay = (n) => new Promise((r) => setTimeout(r, n))
/**
 * Exercise playback, tablet columns and both phone orientations in an isolated profile.
 * @param {Electron.BrowserWindow} win Test window.
 * @param {Function} mini Mini window accessor.
 * @param {Electron.App} app Test runtime.
 * @param {object} native Native adapters under test.
 * @returns {Promise<void>} Exits with test result. @throws None, failures set exit code.
 */
module.exports = async function smoke(win, mini, app, native) {
  const run = (s, w = win) => w.webContents.executeJavaScript(s, true)
  const snap = async (name, w = win) => {
    await w.webContents.capturePage()
    await delay(160)
    return fs.writeFile(
      path.join(process.env.PPLAYER_TEST_DIR, name + '.png'),
      (await w.webContents.capturePage()).toPNG(),
    )
  }
  const wait = async (s) => {
    for (let n = 0; n < 60; n++) {
      if (await run(s)) return
      await delay(100)
    }
    console.error(
      await run(
        '[ready,playing,duration,position,audio.error?.message,audio.src,document.querySelector(\"#toast\").textContent]',
      ),
    )
    throw Error('timeout ' + s)
  }
  win.webContents.on('console-message', (d) => {
    if (d.level === 'error') console.error(d.message)
  })
  try {
    await new Promise((resolve) => win.webContents.once('did-finish-load', resolve))
    await wait('ready && duration>0')
    await run("db.lang='zh';translate();$('toggle').click()")
    await wait('playing && position>0')
    await delay(500)
    await snap('vinyl')
    await run("$('bars').click();$('mini').click()")
    await delay(550)
    await snap('eq')
    await snap('widget', mini())
    assert.equal(await run('levels.length===18 && Math.max(...levels)>2'), true)
    await run("document.getElementById('toggle').click()", mini())
    await wait('!playing')
    await delay(720)
    await snap('paused')
    assert.equal(
      await run(
        "Array.from($('eq').getContext('2d').getImageData(0,0,840,400).data).some((n,i)=>i%4===1&&n>150)",
      ),
      false,
    )
    await run("audio.play = () => new Promise(resolve => { window.completeStart = resolve });command('toggle')")
    await wait("wanted && !playing && $('toggle').dataset.state==='play_loading' && !!window.completeStart")
    await snap('loading')
    await snap('loading-mini', mini())
    assert.equal(await run("document.getElementById('toggle').dataset.state", mini()), 'loading')
    await run("document.getElementById('toggle').click()", mini())
    await wait("!wanted && !playing && $('toggle').dataset.state==='play'")
    await run("delete audio.play;window.completeStart();command('toggle')")
    await wait('ready && playing')
    await run("audio.dispatchEvent(new Event('waiting'))")
    await wait("wanted && !playing && $('toggle').dataset.state==='play_loading'")
    await run("audio.dispatchEvent(new Event('playing'))")
    await wait("playing && $('toggle').dataset.state==='pause'")
    await run("command('toggle')")
    await run("seek(0);command('forward')")
    assert.equal(await run('position'), 5)
    await run("command('rewind')")
    assert.equal(await run('position'), 0)
    await run("command('next')")
    await wait("db.id==='demo_two' && playing")
    await run("seek(1);command('loop');$('status').click();db.lists.push({id:'copy',name:'Copy',tracks:[...demo]});renderList()")
    /** Select a local list. @param {string} id List key. @returns {Promise<boolean>} Dispatch result. @throws Error on missing control. */
    const pick = (id) => run(`document.querySelector('.library-menu select').value='${id}';document.querySelector('.library-menu select').dispatchEvent(new Event('change'))`)
    await pick('copy')
    await wait("ready && !playing && db.list==='copy' && db.id==='demo_one' && db.repeat===0 && db.speed===1")
    await run("load('copy','demo_two',false)")
    await wait('ready')
    await run('seek(3)')
    await pick('demo')
    await wait("ready && playing && db.id==='demo_two' && position>=1 && db.repeat===1 && audio.playbackRate===1.25")
    await pick('copy')
    await wait("ready && !playing && db.id==='demo_two' && Math.abs(position-3)<.2 && db.speed===1")
    await pick('demo')
    await wait('ready && playing')
    const playingReload = new Promise((resolve) => win.webContents.once('did-finish-load', resolve))
    win.reload()
    await playingReload
    await wait("ready && playing && db.list==='demo' && db.id==='demo_two' && position>=1 && db.speed===1.25")
    await run("command('toggle');seek(2);progress(true);panel('stories')")
    const access = "document.querySelector('.access-switch')"
    await snap('access-off')
    assert.equal(await run(access + ".getAttribute('aria-checked')"), 'false')
    await run("document.querySelector('.access-details button').click()")
    await wait("$('modal').open && !document.querySelector('#content input')")
    await snap('terms-preview')
    assert.equal(await run("document.querySelector('footer button').offsetWidth>=132 && document.querySelector('footer button').offsetHeight>=44"), true)
    await run("document.querySelector('footer button').click()")
    await wait("!$('modal').open && !db.consent")
    await run(access + '.click()')
    await wait("$('modal').open")
    await delay(150)
    await snap('terms')
    assert.equal(await run("!db.consent && document.querySelector('footer .accent').disabled"), true)
    await run("$('modal').close();void 0")
    const loaded = new Promise((resolve) => win.webContents.once('did-finish-load', resolve))
    win.reload()
    await loaded
    await wait('ready && duration>0')
    assert.equal(await run("db.id==='demo_two' && db.eq && !playing && Math.abs(position-2)<.3"), true)
    await pick('copy')
    await wait("ready && !playing && Math.abs(position-3)<.2")
    await pick('demo')
    await wait("ready && !playing && Math.abs(position-2)<.3 && db.repeat===1 && db.speed===1.25")
    await run("switchList('copy');switchList('demo');switchList('copy')")
    await wait("ready && db.list==='copy' && !playing && Math.abs(position-3)<.2")
    await run("db.lists.pop();db.view='demo';reconcile()")
    await wait("ready && db.list==='demo' && !db.records.copy && Math.abs(position-2)<.3")
    await assert.rejects(native.page({ path: '/' }))
    assert.throws(() => native.source('https://example.org/sample.mp3'))
    await run("panel('local')")
    await snap('library')
    await run("document.querySelector('.library-menu .list-play').click()")
    await wait("playing && db.id==='demo_two' && position>=1.9 && !$('library').offsetWidth")
    await run("command('toggle');command('queue')")
    await run("$('about').click()")
    await wait("$('modal').open && $('content').textContent.includes(CONFIG.info.description)")
    await snap('about')
    await run("document.querySelector('footer button').click()")
    await wait("!$('modal').open")
    await run("$('queue').click()")
    await wait("!$('library').offsetWidth && document.querySelector('.deck').offsetWidth===innerWidth")
    assert.equal(await run("$('eq').getBoundingClientRect().bottom <= document.querySelector('.switch').getBoundingClientRect().top"), true)
    await snap('collapsed')
    await run("$('disc').click()")
    await snap('collapsed-vinyl')
    await run("$('disc').click()")
    await run("$('queue').click()")
    await wait("$('library').offsetWidth>0")
    await run("document.querySelector('.library-actions button').click()")
    await wait('db.lists[0].tracks.length===4')
    assert.equal(await run('db.lists[0].tracks.length'), 4)
    await run('add(false)')
    assert.equal(await run('db.lists[0].tracks.length'), 4)
    await run("load('demo',db.lists[0].tracks[3].id,true)")
    await wait('ready && playing && duration>0')
    await run("command('toggle')")
    await run('db.consent=true;void 0')
    assert.equal(await run('links(\'<a href="/book/2">Book &amp; test</a>\')[0].title'), 'Book & test')
    await run("db.consent=false;panel('local');$('disc').click()")
    await run('window.toast.hidden=true')
    win.setSize(400, 820)
    await delay(400)
    await run("$('queue').click()")
    await wait("$('library').offsetWidth>0")
    await snap('phone-list')
    await run("document.body.classList.remove('panel')")
    await delay(400)
    await snap('phone')
    await run("load('demo','demo_one',false);db.lang='en';translate()")
    await wait('ready && duration>0')
    await run(
      "for(const lang of Object.keys(CONFIG.strings)){db.lang=lang;translate();if($('toggle').title!==t('play'))throw Error(lang)};db.lang='zh';translate();panel('local');editing=true;renderList()",
    )
    await run('editing=false;renderList()')
    const oldFetch = global.fetch
    let holdChapter = false, releaseChapter, resolutions = 0
    global.fetch = async (url, options) => {
      if (url.includes('xmcdn.com'))
        return new Response(await fs.readFile(path.join(__dirname, 'track_three.wav')), {
          headers: { 'content-type': 'audio/wav', 'content-length': String((await fs.stat(path.join(__dirname, 'track_three.wav'))).size) },
        })
      if (/\/(?:tuijian|category\/1|paihang\/1|search\/test)$/.test(url))
        return new Response('<a href="/book/99">Trial</a><a href="/book/42">Fixture</a><a href="/book/42">Duplicate</a><a href="/book/98">Unknown</a><a href="/book/97">Mismatch</a><aside class="right clear"><a href="/book/96">Sidebar</a><h3>最新有声小说</h3><ol><li><a href="/book/44">Latest</a></li><li><a href="/book/99">Paid</a></li></ol></aside>')
      if (url.endsWith('/category/3')) return new Response('<a href="/book/42">Fixture</a><a href="/book/95">Denied</a><a href="/book/94">Skipped</a>')
      if (url.endsWith('/book/95-1')) return new Response('', {status:403})
      if (url.endsWith('/book/94-1')) throw Error('unexpected request after denial')
      if (url.endsWith('/category/2')) return new Response('<a href="/book/99">Trial</a><a href="/category/2/page/2">Next</a>')
      if (url.endsWith('/book/44-1')) return new Response('<meta name="_b" content="44"><meta name="_cp" content="1"><meta name="_p" content="0">')
      if (url.endsWith('/book/99-1')) return new Response('<meta name="_b" content="99"><meta name="_cp" content="1"><meta name="_p" content="11">')
      if (url.endsWith('/book/98-1')) return new Response('<meta name="_b" content="98"><meta name="_cp" content="1">')
      if (url.endsWith('/book/99')) return new Response('<div class="plist"><a class="f" href="/book/99-1">One</a><a href="/book/99-2">Two</a></div>')
      if (url.endsWith('/book/42'))
        return new Response('<div class="plist"><a class="f" href="/book/42-1">One</a><a class="f" href="/book/42-2">Two</a></div>')
      if (url.endsWith('/nlinka')) {
        resolutions++
        return new Response(JSON.stringify({ url: 'https://audio.xmcdn.com/chapter.wav' }))
      }
      if (url.endsWith('/book/42-1') && holdChapter)
        await new Promise((resolve) => { releaseChapter = resolve })
      const n = url.endsWith('-1') ? '1' : '2'
      return new Response(
        Object.entries({ _b: '42', _cp: n, _p: n === '1' ? '0' : '1', _l: 'test', _c: 'fixture' })
          .map(([k, v]) => '<meta name="' + k + '" content="' + v + '">')
          .join(''),
      )
    }
    await run("panel('stories')")
    await run(access + '.click()')
    await wait("$('modal').open")
    await run("document.querySelector('#content input').click();document.querySelector('footer .accent').click()")
    await wait(access + ".getAttribute('aria-checked')==='true'")
    await snap('access-on')
    await run("visit({kind:'catalog',path:'/category/2',num:1})")
    assert.equal(await run('browse.items.length===0 && browse.more && !browse.error'), true)
    await run("visit({kind:'book',path:'/book/99',book:'99'})")
    assert.equal(await run("browse.error===t('online_restricted')"), true)
    for (const path of ['/category/1', '/paihang/1', '/search/test', '/tuijian']) {
      await run("visit({kind:'catalog',path:'" + path + "',num:1})")
      assert.deepEqual(await run('browse.items.map(x=>x.book)'), path === '/tuijian' ? ['44', '42'] : ['42'])
    }
    assert.equal(resolutions, 0)
    await snap('free-catalog')
    await run("visit({kind:'catalog',path:'/category/3',num:1})")
    assert.equal(await run("browse.error===t('online_forbidden') && browse.items.length===1 && browse.items[0].book==='42'"), true)
    console.log('PASS free-only recommendation, category, TOP, search, partial paywall and pagination')
    holdChapter = true
    assert.equal(await run('browse.items[0].title'), 'Fixture')
    await run("visit({...browse.items[0],kind:'book'})")
    assert.equal(await run('join(browse.items)'), 2)
    assert.deepEqual(await run("host.call('cached')"), [])
    assert.equal(
      await run('resolveStory(db.queue[1]).then(()=>false,e=>e.message)'),
      'online_restricted',
    )
    await run("window.delayedChapter = load('book:42',db.queue[0].id,true);void 0")
    await wait("wanted && !playing && $('toggle').dataset.state==='play_loading'")
    for (let n = 0; !releaseChapter && n < 50; n++) await delay(20)
    assert.equal(typeof releaseChapter, 'function')
    await run("command('toggle')")
    holdChapter = false
    releaseChapter()
    await run('window.delayedChapter')
    assert.equal(resolutions, 0)
    assert.equal(await run("!playing && !wanted && $('toggle').dataset.state==='play'"), true)
    await run("load('book:42',db.queue[0].id,true)")
    await wait("ready && playing && duration>0")
    await run("seek(1);command('toggle')")
    await wait("host.call('listening',{chapter:'42-1'})")
    assert.deepEqual(await run("host.call('cached')"), [])
    const previousResolutions = resolutions
    await run("panel('local')")
    await wait("db.list==='demo' && ready")
    await run("panel('stories');command('toggle')")
    await wait("ready && playing && db.list==='book:42' && position>=1")
    assert.equal(resolutions, previousResolutions)
    await run("command('toggle')")
    assert.equal(await run("host.call('listening',{chapter:'43-1'})"), false)
    assert.equal(await run("host.call('listening',{chapter:'42-1'})"), true)
    assert.equal(await run("host.call('listening',{chapter:'42-2'})"), false)
    assert.equal(await run("host.call('listening',{chapter:'42-1'})"), false)
    await run("load('book:42',db.queue[0].id,true)")
    await wait("ready && playing && duration>0")
    await wait("host.call('listening',{chapter:'42-1'})")
    await run("seek(duration-0.25)")
    await wait("db.id==='story:42-2' && !wanted")
    assert.equal(await run("host.call('listening',{chapter:'42-1'})"), false)
    await run('cacheOne(db.queue[0])')
    assert.deepEqual(await run("host.call('cached')"), ['42-1'])
    await run("void load('book:42',db.queue[1].id,true)")
    await wait("!wanted && !playing && $('toggle').dataset.state==='play' && !$('toast').hidden")
    await run("$('toast').hidden=true;load('book:42',db.queue[0].id,true)")
    await run("host.call('forgetListening',{book:'42'})")
    assert.deepEqual(await run("host.call('cached')"), ['42-1'])
    await wait('ready && playing && duration>0')
    await run("seek(1);join([{book:'43',chapter:'43-1',title:'Second',number:1,id:'story:43-1'}]);visit({kind:'queue'})")
    /** Select the book using the queue menu. @param {string} id Book key. @returns {Promise<boolean>} Dispatch result. @throws Error on missing control. */
    const pickBook = (id) => run(`document.querySelector('#tools select').value='${id}';document.querySelector('#tools select').dispatchEvent(new Event('change'))`)
    await pickBook('book:43')
    await wait("!playing && db.id==='story:43-1' && position===0 && queueOf(db.list).length===1")
    assert.equal(await run("document.querySelectorAll('#rows .row').length"), 1)
    await pickBook('book:42')
    await wait("ready && playing && position>=1 && queueOf(db.list).length===2")
    await run("panel('local')")
    await wait("ready && !playing && db.list==='demo'")
    await run("panel('stories')")
    await wait("ready && playing && db.list==='book:42' && position>=1")
    await snap('book-resume')
    await run("command('toggle');document.querySelector('.book-menu .list-play').click()")
    await wait("playing && position>=1 && db.list==='book:42' && !document.body.classList.contains('panel')")
    await run("panel('stories')")
    await run(access + '.click()')
    await wait("!playing && !db.consent && db.list==='demo'")
    await assert.rejects(native.page({ path: '/' }))
    global.fetch = oldFetch
    win.setSize(768, 1024)
    await delay(350)
    await run("panel('local');db.eq=false;refresh()")
    await wait("$('library').offsetWidth > 0 && $('library').offsetWidth < innerWidth")
    await snap('tablet')
    win.setMinimumSize(300, 300)
    win.setSize(390, 844)
    await delay(350)
    await run("usePhoneLayout();translate()")
    await snap('handset')
    await run("$('queue').click()")
    await wait("!!document.querySelector('.playlist-card')")
    await snap('handset-list')
    await run("seek(2);document.querySelector('.playlist-card .list-play').click()")
    await wait("playing && position>=1.9 && !document.body.classList.contains('panel')")
    await run("command('toggle');command('queue')")
    await wait("!!document.querySelector('.playlist-card')")
    await run("document.querySelector('.playlist-card .item').click()")
    await wait("!!document.querySelector('.library-actions')")
    await run("$('close').click();$('close').click()")
    win.setSize(844, 390)
    await delay(350)
    await wait("!$('library').offsetWidth && $('queue').offsetWidth>0")
    await snap('handset-landscape')
    await run("load('demo','demo_two',false,2)")
    await wait("ready && Math.abs(audio.currentTime-2)<.2")
    await run(`save = () => {
      const legacy = { ...db }
      delete legacy.records
      delete legacy.speed
      localStorage.setItem('player', JSON.stringify(legacy))
    };save()`)
    const legacyReload = new Promise((resolve) => win.webContents.once('did-finish-load', resolve))
    win.reload()
    await legacyReload
    await wait("ready && !playing && db.records.demo.id==='demo_two' && Math.abs(position-2)<.3")
    console.log(
      'PASS local import, deduplication, offline catalogue fixtures, restricted chapter, manual cache, opt-out',
    )
    console.log('PASS temporary playback cache, no repeat resolution, per-book replacement, completion and manual cache isolation')
    console.log('PASS loading, mini cancellation, buffering, failed source, direct local and book play')
    console.log('PASS audio, EQ, widget, seeking, consent, per-list and per-book resume, speed, deletion, reload, mobile layout')
    app.exit(0)
  } catch (error) {
    console.error(error)
    app.exit(1)
  }
}
