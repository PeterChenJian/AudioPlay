// ports/desktop/mini.js v1.9.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T19:20:51+08:00
// desc: 绑定桌面五键迷你窗口，让它与主播放器共用同一队列。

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
    btn.innerHTML = icon(key === 'toggle' ? (state.playing ? 'pause' : 'play') : key)
    btn.title = state.labels[i]
  })
})
