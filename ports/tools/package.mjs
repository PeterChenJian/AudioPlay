// ports/tools/package.mjs v1.9.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T20:11:24+08:00
// desc: 规范 Debian 包目录和文件权限，让 GNOME 能发现并启动播放器。

import fs from 'node:fs'
import { resolve, dirname, join, basename } from 'node:path'
import { fileURLToPath } from 'node:url'
import { execFileSync as exec } from 'node:child_process'
import { createHash } from 'node:crypto'
import { packager } from '@electron/packager'
const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..')
process.chdir(root)
const work = resolve('build/ports-work'),
  bundle = join(work, 'desktop')
const info = JSON.parse(fs.readFileSync(join(work, 'build-info.json')))
const out = resolve('build/PPlayer-' + info.version)
if (fs.existsSync(join(bundle, 'smoke.cjs')))
  throw Error('Run prepare.mjs without --test before packaging')
const revision = fs.readFileSync('version.properties', 'utf8').match(/^deb\.revision=([1-9]\d*)$/m)?.[1]
if (!revision) throw Error('Missing Debian package revision')
const debVersion = info.version + '-' + revision
const requested = process.argv.slice(2)
const targets = {
  'linux-x64': 'Ubuntu-amd64',
  'win32-x64': 'Windows-x64',
  'darwin-arm64': 'macOS-arm64',
  'darwin-x64': 'macOS-x64',
}
const checks = JSON.parse(fs.readFileSync('ports/node_modules/electron/checksums.json'))
/** Compute an artifact digest. @param {string} f Path. @returns {string} SHA-256. @throws Error on IO failure. */
const sha = (f) => createHash('sha256').update(fs.readFileSync(f)).digest('hex')
const zipDir = process.env.ELECTRON_ZIP_DIR
for (const key of requested.length ? requested : Object.keys(targets)) {
  if (!targets[key]) throw Error(key)
  const [platform, arch] = key.split('-')
  const filename = 'electron-v' + info.tools.electron + '-' + key + '.zip'
  if (zipDir && sha(join(zipDir, filename)) !== checks[filename])
    throw Error('Unverified runtime ' + filename)
  const [dir] = await packager({
    dir: bundle,
    name: info.name,
    appBundleId: info.applicationId,
    appVersion: info.version,
    appCopyright: info.copyright,
    out: join(work, 'packed'),
    platform,
    arch,
    overwrite: true,
    prune: false,
    asar: false,
    electronVersion: info.tools.electron,
    electronZipDir: zipDir,
    icon: platform === 'linux' ? undefined : join(work, platform === 'win32' ? 'app.ico' : 'app.icns'),
  })
  const asset = join(
    out,
    info.name + '-' + (platform === 'linux' ? debVersion : info.version) + '-' + targets[key] + (platform === 'linux' ? '.deb' : '.zip'),
  )
  if (platform === 'linux') {
    const deb = join(work, 'deb')
    fs.rmSync(deb, { recursive: true, force: true })
    for (const d of [
      'DEBIAN',
      'usr/share/applications',
      'usr/share/icons/hicolor/512x512/apps',
      'usr/bin',
      'opt',
    ])
      fs.mkdirSync(join(deb, d), { recursive: true })
    fs.cpSync(dir, join(deb, 'opt/PPlayer'), { recursive: true, verbatimSymlinks: true })
    fs.copyFileSync('ports/icon.png', join(deb, 'usr/share/icons/hicolor/512x512/apps/pplayer.png'))
    fs.symlinkSync('/opt/PPlayer/PPlayer', join(deb, 'usr/bin/pplayer'))
    fs.writeFileSync(
      join(deb, 'usr/share/applications/pplayer.desktop'),
      '[Desktop Entry]\nType=Application\nName=PPlayer\nExec=/opt/PPlayer/PPlayer\nIcon=pplayer\nName[zh_CN]=PPlayer 纯听\nCategories=AudioVideo;Audio;Music;Player;\nTerminal=false\n',
    )
    fs.writeFileSync(
      join(deb, 'DEBIAN/control'),
      'Package: pplayer\nVersion: ' +
        debVersion +
        '\nArchitecture: amd64\nMaintainer: ' +
        info.author +
        ' <peter.chen@30tech.net>\nDepends: libgtk-3-0 | libgtk-3-0t64, libnss3, libasound2 | libasound2t64, libatk-bridge2.0-0 | libatk-bridge2.0-0t64, libgbm1, libxss1, libx11-6, libxkbcommon0, libdrm2, libxcomposite1, libxdamage1, libxrandr2, libcups2 | libcups2t64\nDescription: PPlayer offline audio and audiobook player\n',
    )
    // Electron 的临时目录可能为 0700。打包前显式设置权限，保留二进制执行位并跳过链接。
    fs.chmodSync(deb, 0o755)
    for (const relative of fs.readdirSync(deb, { recursive: true })) {
      const file = join(deb, relative)
      const st = fs.lstatSync(file)
      if (!st.isSymbolicLink())
        fs.chmodSync(file, st.isDirectory() || (st.mode & 0o111) ? 0o755 : 0o644)
    }
    fs.chmodSync(join(deb, 'opt/PPlayer/chrome-sandbox'), 0o4755)
    exec('dpkg-deb', ['--root-owner-group', '-Zxz', '-z3', '--build', deb, asset], { stdio: 'inherit' })
    exec('dpkg-deb', ['--info', asset], { stdio: 'inherit' })
  } else {
    fs.rmSync(asset, { force: true })
    const mac = platform === 'darwin'
    exec('zip', ['-q', '-1', '-y', '-r', asset, mac ? 'PPlayer.app' : basename(dir)], {
      cwd: mac ? dir : dirname(dir),
      stdio: 'inherit',
    })
    exec('unzip', ['-tq', asset], { stdio: 'inherit' })
  }
  const sha256 = sha(asset)
  fs.writeFileSync(
    asset + '.build-info.json',
    JSON.stringify({ ...info, ...(platform === 'linux' ? { debVersion, packaged: new Date().toISOString() } : {}), platform, arch, asset: basename(asset), sha256 }, null, 2),
  )
  fs.writeFileSync(asset + '.sha256', sha256 + '  ' + basename(asset) + '\n')
  console.log(asset, sha256)
}
