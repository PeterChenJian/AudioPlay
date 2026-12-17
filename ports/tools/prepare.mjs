// ports/tools/prepare.mjs v1.9.11 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-17T10:11:53+08:00
// desc: 从同一份公开文档提取中英文离线隐私政策，避免应用与网站文案分歧。

import { fingerprint } from '../../tools/fingerprint.mjs'
import fs from 'node:fs'
import { resolve, dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import sharp from 'sharp'
import pngToIco from 'png-to-ico'
const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..')
process.chdir(root)
/** Read a UTF-8 input. @param {string} f Path. @returns {string} Contents. @throws Error on IO failure. */
const read = (f) => fs.readFileSync(f, 'utf8')
const info = Object.fromEntries(
  read('version.properties')
    .split(/\r?\n/)
    .filter((l) => l.startsWith('app.'))
    .map((l) => [l.slice(4, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]),
)
const version = info.version
const out = resolve('build/PPlayer-' + version),
  work = resolve('build/ports-work'),
  web = join(work, 'web')
fs.mkdirSync(out, { recursive: true })
fs.mkdirSync(work, { recursive: true })
const head = fs.existsSync('.git/HEAD') ? read('.git/HEAD').trim() : ''
const commit =
  head.startsWith('ref: ') && fs.existsSync('.git/' + head.slice(5))
    ? read('.git/' + head.slice(5)).trim()
    : head.match(/^[a-f0-9]{40}$/)?.[0] || process.env.PPLAYER_COMMIT || 'local'
const electronVersion = JSON.parse(read('ports/package.json')).devDependencies.electron
const record = fingerprint()
fs.writeFileSync(join(out, 'source-fingerprint.json'), JSON.stringify(record, null, 2) + '\n')
const manifest = {
  sourceSha256: record.sourceSha256,
  ...info,
  commit,
  built: new Date().toISOString(),
  tools: { node: process.version, electron: electronVersion },
}
const strings = {}
for (const [locale, dir] of Object.entries({
  en: '',
  zh: '-zh',
  'zh-Hant': '-b+zh+Hant',
  ja: '-ja',
  ko: '-ko',
  fr: '-fr',
  es: '-es',
})) {
  const xml = read('app/src/main/res/values' + dir + '/strings.xml')
  strings[locale] = Object.fromEntries(
    [...xml.matchAll(/<string name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)].map(([, k, v]) => [
      k,
      v
        .replaceAll('\\n', '\n')
        .replaceAll("\\'", "'")
        .replaceAll('\\"', '"')
        .replaceAll('&amp;', '&')
        .replaceAll('&lt;', '<')
        .replaceAll('&gt;', '>'),
    ]),
  )
}
const sections = read('docs/apple/privacy.md').replaceAll('\r\n', '\n').split(/^## (?:English|简体中文)$/m)
if (sections.length !== 3 || sections.slice(1).some((s) => !s.trim())) throw Error('Missing privacy policy')
const privacy = { en: sections[1].trim(), zh: sections[2].trim() }
fs.rmSync(web, { recursive: true, force: true })
fs.cpSync('ports/app', web, { recursive: true })
fs.copyFileSync('ports/icon.png', join(web, 'icon.png'))
for (const n of ['one', 'two', 'three'])
  fs.copyFileSync('app/src/main/res/raw/track_' + n + '.wav', join(web, 'track_' + n + '.wav'))
fs.writeFileSync(
  join(web, 'config.js'),
  'const CONFIG=' + JSON.stringify({ info: manifest, strings, privacy }) + '\n',
)
fs.writeFileSync(join(work, 'build-info.json'), JSON.stringify(manifest, null, 2))
const bundle = join(work, 'desktop')
fs.rmSync(bundle, { recursive: true, force: true })
fs.cpSync(web, bundle, { recursive: true })
fs.cpSync('ports/desktop', bundle, { recursive: true })
fs.writeFileSync(
  join(bundle, 'package.json'),
  JSON.stringify({
    name: 'pplayer',
    productName: info.name,
    version,
    author: info.author,
    description: info.description,
    main: 'main.cjs',
  }),
)
if (process.argv.includes('--test')) fs.copyFileSync('ports/tests/smoke.cjs', join(bundle, 'smoke.cjs'))
const deps = JSON.parse(read('ports/package-lock.json')).packages
for (const [name, dep] of Object.entries(deps)) {
  if (!name || dep.dev || !name.startsWith('node_modules/')) continue
  fs.cpSync(join('ports', name), join(bundle, name), { recursive: true })
}
const art = read('app/src/main/res/drawable/widget_cover.xml')
const paths = [...art.matchAll(/<path\s+([^>]+)>/g)].map(([, s]) => {
  const attrs = Object.fromEntries(
    [...s.matchAll(/android:(\w+)="([^"]*)"/g)].map(([, key, value]) => [key, value]),
  )
  return (
    '<path d="' +
    attrs.pathData +
    '" fill="' +
    (attrs.fillColor || 'none') +
    '" stroke="' +
    (attrs.strokeColor || 'none') +
    '" stroke-width="' +
    (attrs.strokeWidth || 0) +
    '"/>'
  )
})
const svg =
  '<svg xmlns="http://www.w3.org/2000/svg" width="300" height="300" viewBox="0 0 100 100">' +
  paths.join('') +
  '</svg>'
await sharp(Buffer.from(svg)).png().toFile(join(bundle, 'cover.png'))
const icons = []
for (const [tag, size] of [
  ['icp4', 16],
  ['icp5', 32],
  ['icp6', 64],
  ['ic07', 128],
  ['ic08', 256],
  ['ic09', 512],
  ['ic10', 1024],
]) {
  const png = await sharp('ports/icon.png').resize(size).png().toBuffer(),
    header = Buffer.alloc(8)
  header.write(tag)
  header.writeUInt32BE(png.length + 8, 4)
  icons.push(header, png)
}
const icns = Buffer.concat([Buffer.alloc(8), ...icons])
icns.write('icns')
icns.writeUInt32BE(icns.length, 4)
fs.writeFileSync(join(work, 'app.icns'), icns)
fs.writeFileSync(join(work, 'app.ico'), await pngToIco('ports/icon.png'))
await sharp('ports/icon.png')
  .resize(1024)
  .flatten({ background: '#102334' })
  .png()
  .toFile(join(work, 'ios-icon.png'))
console.log(out, manifest.commit)
