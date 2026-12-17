// tools/fingerprint.test.mjs v1.9.10 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-17T09:31:20+08:00
// updated: 2026-12-17T09:33:57+08:00
// desc: 验证重命名后可定位原始实现，并排除 Android 共享导入语句误报。

import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { compare } from './compare-source.mjs'
import { fingerprint, root, source } from './fingerprint.mjs'

test('source identity and offline comparison', () => {
  const dir = mkdtempSync(join(tmpdir(), 'pplayer-'))
  try {
    const original = 'ports/app/player.js'
    const text = source(join(root, original))
    const record = fingerprint()
    assert.deepEqual(record, fingerprint())
    const file = join(dir, 'renamed.js')
    writeFileSync(file, text.replaceAll('\n', '\r\n'))
    const exact = compare(dir).matches.find((m) => m.original === original)
    assert.equal(exact.exact, true)
    assert.equal(exact.candidateSha256, record.files[original])
    writeFileSync(file, text.replaceAll('position', 'cursor').replace(/^\/\/.*$/gm, '').replaceAll('\n', '\n   '))
    const similar = compare(dir).matches.find((m) => m.original === original)
    assert.equal(similar.exact, false)
    assert.ok(similar.sharedWindows > 100 && similar.candidateLine > 0)
    const kotlin = 'app/src/main/java/net/tech30/pplayer/ImportJob.kt'
    const renamed = join(dir, 'Chooser.kt')
    writeFileSync(renamed, source(join(root, kotlin)).replaceAll('ImportJob', 'Chooser').replaceAll('processed', 'checkedItems'))
    assert.deepEqual(compare(renamed).matches.map((m) => m.original), [kotlin])
    rmSync(renamed)
    writeFileSync(file, 'export const unrelated = 42')
    assert.deepEqual(compare(dir).matches, [])
    assert.deepEqual(compare(join(root, 'ports/app')).matches.filter((m) => !m.exact), [])
  } finally { rmSync(dir, { recursive: true, force: true }) }
})
