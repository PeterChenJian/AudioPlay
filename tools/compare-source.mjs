// tools/compare-source.mjs v1.9.10 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-17T09:31:20+08:00
// updated: 2026-12-17T09:33:57+08:00
// desc: 离线定位相同和相似源码，忽略包名与导入声明，减少框架样板误报。

import { lstatSync, readdirSync } from 'node:fs'
import { extname, join, relative, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { fingerprint, root, source, sha } from './fingerprint.mjs'

const width = 40
const language = { '.js': 'js', '.cjs': 'js', '.mjs': 'js', '.kt': 'kt', '.swift': 'swift' }
const keywords = new Set(('val var let const fun func function class object private public return if else when switch ' +
  'case break continue throw try catch guard for while do in of is as import true false null nil this self async await new').split(' '))

/** Skip package and import lines, retaining the line numbers of token matches. @param {string} text Source. @returns {Map<string,number>} Unique window hashes and first lines. @throws Error if SHA-256 is unavailable. */
function windows(text) {
  text = text.replace(/^[ \t]*(?:package|import)[ \t]+[^\n;]*;?/gm, '')
  const tokens = [], lines = [], result = new Map()
  const pattern = /\/\/[^\n]*|\/\*[\s\S]*?\*\/|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|\x60[^\x60]*\x60|[\p{L}_$][\p{L}\p{N}_$]*|\d+|\S/gu
  let line = 1, end = 0
  for (const match of text.matchAll(pattern)) {
    const value = match[0]
    line += text.slice(end, match.index).split('\n').length - 1
    end = match.index + value.length
    if (!value.startsWith('//') && !value.startsWith('/*')) {
      const identifier = /^[\p{L}_$]/u.test(value) && !keywords.has(value)
      tokens.push(identifier ? 'ID' : /^["'\x60]/.test(value) ? 'STR' : value)
      lines.push(line)
    }
    line += value.split('\n').length - 1
    if (tokens.length === width) {
      const hash = sha(tokens.join(' '))
      if (!result.has(hash)) result.set(hash, lines[0])
      tokens.shift()
      lines.shift()
    }
  }
  return result
}

/** Walk only candidate code, without following links. @param {string} path File or tree. @yields {string} Source paths. @throws Error on failed reads. */
function* candidates(path) {
  const stat = lstatSync(path)
  if (stat.isDirectory()) {
    for (const name of readdirSync(path).sort()) {
      if (!['.git', '.gradle', 'build', 'build-manual', 'node_modules'].includes(name)) yield* candidates(join(path, name))
    }
  } else if (stat.isFile() && language[extname(path)]) yield path
}

/** Locate exact files and similar token sequences without running candidate code.
 * @param {string} target Candidate file or directory.
 * @param {string} base Trusted source checkout.
 * @returns {object} Reference identity and matching locations, not a legal conclusion.
 * @throws Error for missing or unreadable inputs.
 */
export function compare(target, base = root) {
  const { files, ...reference } = fingerprint(base)
  const originals = Object.keys(files).filter((name) => language[extname(name)]).map((name) => ({
    name, features: windows(source(join(base, name))),
  }))
  const matches = []
  let scanned = 0
  for (const path of candidates(target)) {
    scanned++
    const text = source(path), digest = sha(text), features = windows(text)
    for (const { name, features: original } of originals) {
      if (language[extname(name)] !== language[extname(path)]) continue
      const exact = digest === files[name]
      const shared = [...original.keys()].filter((hash) => features.has(hash))
      if (!exact && shared.length < 12) continue
      const first = shared[0]
      matches.push({ original: name, candidate: relative(target, path) || path.split(/[\\/]/).pop(),
        candidateSha256: digest, exact, originalLine: original.get(first) ?? 1, candidateLine: features.get(first) ?? 1,
        sharedWindows: shared.length, originalWindows: original.size, candidateWindows: features.size })
    }
  }
  if (!scanned) throw Error('No supported source files found')
  return { reference, scanned, windowTokens: width, matches }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.length !== 3) throw Error('Usage: node tools/compare-source.mjs <candidate file or directory>')
  console.log(JSON.stringify(compare(resolve(process.argv[2])), null, 2))
}
