// ports/app/icons.js v1.9.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T19:20:51+08:00
// desc: 为各端主界面与桌面迷你播放器提供相同的矢量播控符号。

const paths = {
  play: 'M7 4L20 12 7 20Z',
  pause: 'M6 4H10V20H6Z M14 4H18V20H14Z',
  previous: 'M5 5H8V19H5Z M19 5L9 12 19 19Z',
  next: 'M16 5H19V19H16Z M5 5L15 12 5 19Z',
  list: 'M4 6H20 M4 12H20 M4 18H14',
  close: 'M6 6L18 18 M6 18L18 6',
  repeat: 'M5 15V9Q5 6 8 6H19L16 3 M19 9V15Q19 18 16 18H5L8 21',
  window: 'M3 5H21V19H3Z M12 11H18V16H12Z',
  disc: 'M12 2A10 10 0 1 1 11.99 2 M12 9A3 3 0 1 1 11.99 9',
  eq: 'M3 9V15 M7 4V20 M11 7V17 M15 10V14 M19 6V18',
  forward: 'M13 2L17 5 13 8 M17 5H11A8 8 0 1 0 20 12',
  remove: 'M4 6H20 M6 6L7 21H17L18 6 M10 3H14 M10 10V17 M14 10V17',
  add: 'M12 4V20 M4 12H20',
  back: 'M20 12H4L11 5 M4 12L11 19',
  download: 'M12 3V16L7 11 M12 16L17 11 M4 18V21H20V18',
}
/** Build a control from static path data. @param {string} name Symbol key. @returns {string} Safe SVG. @throws None. */
function icon(name) {
  const fill = ['play', 'pause', 'previous', 'next'].includes(name)
  const step = name === 'forward' || name === 'rewind'
  return (
    '<svg viewBox="0 0 24 24" aria-hidden="true"><path stroke="currentColor" stroke-width="' +
    (fill ? 1 : 1.75) +
    '" fill="' +
    (fill ? 'currentColor' : 'none') +
    '" stroke-linecap="round" stroke-linejoin="round" ' +
    (name === 'rewind' ? 'transform="translate(24 0) scale(-1 1)"' : '') +
    ' d="' +
    paths[name === 'rewind' ? 'forward' : name] +
    '"/>' +
    (step
      ? '<text x="12" y="16.5" text-anchor="middle" fill="currentColor" font-size="10" font-weight="700">5</text>'
      : '') +
    '</svg>'
  )
}
