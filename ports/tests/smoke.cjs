// ports/tests/smoke.cjs v1.9.11 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-17T10:18:32+08:00
// desc: 验证手机可读到政策末尾、切换语言返回顶部及正常关闭。

const fs = require('node:fs/promises')
const path = require('node:path')
const assert = require('node:assert/strict')
/** Wait for the renderer. @param {number} n Milliseconds. @returns {Promise<void>} Timer. @throws None. */
const delay = (n) => new Promise((r) => setTimeout(r, n))
/**
 * Exercise the privacy reader, work identity, playback, tablet columns and both phone orientations in an isolated profile.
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
    await run("command('toggle');seek(2);progress(true);save=()=>localStorage.setItem('player', JSON.stringify({...db,list:'book:42',id:'story:42-1',consent:true,queue:[{chapter:'42-1'}]}));save()")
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
    assert.equal(await run("!$('stories') && !('consent' in db) && !('queue' in db)"), true)
    await assert.rejects(native.playable({url:'https://example.org/sample.mp3'}), /not imported/)
    await assert.rejects(native.invoke({sender:win.webContents}, 'page', {}), /unsupported/)
    await run("panel('local')")
    await snap('library')
    await run("document.querySelector('.library-menu .list-play').click()")
    await wait("playing && db.id==='demo_two' && position>=1.9 && !$('library').offsetWidth")
    await run("command('toggle');command('queue')")
    await run("$('about').click()")
    await wait("$('modal').open && $('content').textContent.includes(CONFIG.info.description)")
    assert.equal(await run("$('content').textContent.includes(CONFIG.info.workId) && $('content').textContent.includes(CONFIG.info.sourceSha256.slice(0,16))"), true)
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
    await run("panel('local');$('disc').click()")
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
    win.setSize(768, 1024)
    await delay(350)
    await run("panel('local');db.eq=false;refresh()")
    await wait("$('library').offsetWidth > 0 && $('library').offsetWidth < innerWidth")
    await snap('tablet')
    win.setMinimumSize(300, 300)
    win.setSize(390, 844)
    await delay(350)
    await run("usePhoneLayout();translate();window.pplayerDevice='phone';$('about').click()")
    await wait("$('modal').open && !!$('privacyPolicy')")
    await snap('privacy-entry')
    await run("$('privacyPolicy').click()")
    await wait("$('content').textContent.includes('peter.chen@30tech.net')")
    await snap('privacy')
    await run("$('content').scrollTop = $('content').scrollHeight")
    await wait("$('content').scrollTop > 0 && $('content').lastElementChild.getBoundingClientRect().bottom <= $('content').getBoundingClientRect().bottom + 1")
    await snap('privacy-end')
    const firstPolicy = await run("$('content').textContent")
    await run("$('privacyPolicy').click()")
    assert.notEqual(await run("$('content').textContent"), firstPolicy)
    assert.equal(await run("$('content').scrollTop"), 0)
    await run("delete window.pplayerDevice;document.querySelector('footer .accent').click()")
    await wait("!$('modal').open")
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
    console.log('PASS local-only upgrade, import, EQ, widget, seeking, per-list resume, speed, deletion, reload, mobile layout')
    win.setSize(1120, 780)
    const fixture = path.join(process.env.PPLAYER_TEST_DIR, 'fixture')
    const deep = path.join(fixture, 'a/b/c/d/e/f/g/h')
    await fs.mkdir(deep, { recursive: true })
    const sample = path.join(__dirname, 'track_one.wav')
    for (let i = 0; i < 1200; i++) await fs.link(sample, path.join(fixture, i + '.wav'))
    await fs.link(sample, path.join(deep, '0.wav'))
    const before = await run("panel('local');currentList().tracks.length")
    await run("void add(true)")
    await wait("!$('importPanel').hidden && currentList().tracks.length>" + before)
    await run("load(currentList().id,currentList().tracks.at(-1).id,true);$('cancelImport').click()")
    await wait("!importing && playing")
    const partial = await run("currentList().tracks.length")
    assert(partial > before && partial < before + 1201)
    await run("panel('local');void add(true)")
    await wait("!$('importPanel').hidden")
    await snap('import')
    await wait("!importing")
    assert.equal(await run('currentList().tracks.length'), before + 1201)
    await fs.link(sample, path.join(deep, 'delta.wav'))
    await run("add(true)")
    assert.equal(await run('currentList().tracks.length'), before + 1202)
    console.log('PASS cancellation, playback, 1201 files, 8 nested directories, delta +1')
    app.exit(0)
  } catch (error) {
    console.error(error)
    app.exit(1)
  }
}
