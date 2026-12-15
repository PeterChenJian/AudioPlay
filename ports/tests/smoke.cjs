// ports/tests/smoke.cjs v1.9.3 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T20:55:46+08:00
// desc: 实测平板竖屏双栏和手机横竖屏两排播控及列表导航。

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
    await run("seek(0);command('forward')")
    assert.equal(await run('position'), 5)
    await run("command('rewind')")
    assert.equal(await run('position'), 0)
    await run("command('next')")
    await wait("db.id==='demo_two' && playing")
    await run("audio.pause();seek(2);progress(true);panel('stories')")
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
    await assert.rejects(native.page({ path: '/' }))
    assert.throws(() => native.source('https://example.org/sample.mp3'))
    await run("panel('local')")
    await snap('library')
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
    global.fetch = async (url, options) => {
      if (url.includes('xmcdn.com'))
        return new Response(await fs.readFile(path.join(__dirname, 'track_three.wav')), {
          headers: { 'content-type': 'audio/wav' },
        })
      if (url.endsWith('/tuijian')) return new Response('<a href="/book/42">Fixture</a>')
      if (url.endsWith('/book/42'))
        return new Response('<a href="/book/42-1">One</a><a href="/book/42-2">Two</a>')
      if (url.endsWith('/nlinka'))
        return new Response(JSON.stringify({ url: 'https://audio.xmcdn.com/chapter.wav' }))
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
    await run("visit({kind:'catalog',path:'/tuijian',num:1})")
    assert.equal(await run('browse.items[0].title'), 'Fixture')
    await run("visit({...browse.items[0],kind:'book'})")
    assert.equal(await run('join(browse.items)'), 2)
    assert.deepEqual(await run("host.call('cached')"), [])
    assert.equal(
      await run('resolveStory(db.queue[1]).then(()=>false,e=>e.message)'),
      'online_restricted',
    )
    await run('cacheOne(db.queue[0])')
    assert.deepEqual(await run("host.call('cached')"), ['42-1'])
    await run("load('online',db.queue[0].id,true)")
    await wait('ready && playing && duration>0')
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
    await run("document.querySelector('.playlist-card .item').click()")
    await wait("!!document.querySelector('.library-actions')")
    await run("$('close').click();$('close').click()")
    win.setSize(844, 390)
    await delay(350)
    await wait("!$('library').offsetWidth && $('queue').offsetWidth>0")
    await snap('handset-landscape')
    console.log(
      'PASS local import, deduplication, offline catalogue fixtures, restricted chapter, manual cache, opt-out',
    )
    console.log('PASS audio, EQ, widget, seeking, consent, playlist, restoration, mobile layout')
    app.exit(0)
  } catch (error) {
    console.error(error)
    app.exit(1)
  }
}
