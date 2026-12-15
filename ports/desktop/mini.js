// ports/desktop/mini.js v1.9.5 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T22:51:40+08:00
// desc: 让迷你窗口的播放键与主播放器同步显示加载状态和取消提示。

const keys = ['previous', 'rewind', 'toggle', 'forward', 'next']
for (const command of keys) {
  const btn = document.createElement('button')
  btn.id = command
  btn.onclick = () => playerHost.call('control', { command })
  document.querySelector('nav').append(btn)
}
document.querySelector('#close').onclick = () => playerHost.call('close')
document.querySelector('#title').onclick = document.querySelector('img').onclick = () =>
  playerHost.call('open')
playerHost.listen(({ state, cover }) => {
  if (!state) return
  document.querySelector('img').src = cover || 'cover.png'
  document.querySelector('#title').textContent = state.title
  keys.forEach((key, i) => {
    const btn = document.getElementById(key)
    const symbol = key === 'toggle' ? (state.loading ? 'loading' : state.playing ? 'pause' : 'play') : key
    if (btn.dataset.state !== symbol) {
      btn.dataset.state = symbol
      btn.innerHTML = icon(symbol)
    }
    btn.setAttribute('aria-label', state.labels[i])
    btn.title = state.labels[i]
  })
})
