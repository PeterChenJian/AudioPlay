// tools/fingerprint.mjs v1.9.11 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-17T09:28:39+08:00
// updated: 2026-12-17T10:11:53+08:00
// desc: 将应用内政策与 Apple 隐私清单纳入作品指纹，便于复核发布内容。

import { createHash } from 'node:crypto'
import { readFileSync, readdirSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

export const root = fileURLToPath(new URL('../', import.meta.url))

/** Hash UTF-8 data. @param {string} text Canonical input. @returns {string} SHA-256 hex. @throws Error if SHA-256 is unavailable. */
export function sha(text) {
  return createHash('sha256').update(text).digest('hex')
}

/** Read a source file. @param {string} path File location. @returns {string} LF-normalized text. @throws Error on read failure. */
export function source(path) {
  return readFileSync(path, 'utf8').replace(/\r\n?/g, '\n')
}

/** Collect shipped source and manifest paths, ignoring symlinks. @param {string} base Repository root. @param {string} dir Relative directory. @returns {string[]} Portable paths. @throws Error for unreadable directories. */
function paths(base, dir) {
  const result = []
  for (const entry of readdirSync(join(base, dir), { withFileTypes: true })) {
    const name = dir + '/' + entry.name
    if (entry.isDirectory()) result.push(...paths(base, name))
    if (entry.isFile() && /\.(kt|swift|js|cjs|html|css|xml|xcprivacy)$/.test(name)) result.push(name)
  }
  return result
}

/** Generate the common source record including bundled privacy disclosures. @param {string} base Project root. @returns {object} Versioned digest and per-file hashes. @throws Error when required inputs are missing. */
export function fingerprint(base = root) {
  const meta = Object.fromEntries(source(join(base, 'version.properties')).split('\n')
    .filter((line) => line.startsWith('app.')).map((line) => [line.slice(4, line.indexOf('=')), line.slice(line.indexOf('=') + 1)]))
  if (!meta.version || !/^[A-F0-9]{6}(-[A-F0-9]{6}){2}$/.test(meta.workId)) throw Error('Invalid project identity')
  const dirs = ['app/src', 'ports/app', 'ports/desktop', 'ports/ios']
  const names = ['LICENSE', 'version.properties', 'docs/apple/privacy.md', ...dirs.flatMap((dir) => paths(base, dir))].sort()
  const files = Object.fromEntries(names.map((name) => [name, sha(source(join(base, name)))]))
  return { schema: 1, workId: meta.workId, version: meta.version, sourceSha256: sha(JSON.stringify(files)), files }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const record = fingerprint()
  console.log(process.argv[2] === '--digest' ? record.sourceSha256 : JSON.stringify(record, null, 2))
}
