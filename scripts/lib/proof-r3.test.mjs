// node --test scripts/lib/proof-r3.test.mjs
import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { r3Sections } from './proof-r3.mjs'

const run = (costs) => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'mizan-proof-'))
  try {
    const dir = path.join(root, 'eval', 'results')
    fs.mkdirSync(dir, { recursive: true })
    costs.forEach((totalUsdMicros, i) =>
      fs.writeFileSync(path.join(dir, `${i}.json`), JSON.stringify({
        date: '2026-12-28', useCase: 'match-suggest', items: [{}], metrics: { precision: { k: 4, n: 5 } }, cost: { totalUsdMicros },
      })))
    const readJson = (file) => (fs.existsSync(file) ? { value: JSON.parse(fs.readFileSync(file, 'utf8')) } : { missing: 'missing' })
    return r3Sections({ root, artifactsDir: path.join(root, 'none'), readJson, show: (file) => path.basename(file) }).sections.aiSpend
  } finally {
    fs.rmSync(root, { recursive: true })
  }
}

test('known costs are added up', () => {
  const spend = run([1_000_000, 3_000_000])
  assert.equal(spend.liveUsd, 4)
  assert.equal(spend.costPerCorrectSuggestionUsd, 0.5)
  assert.equal('missing' in spend, false)
})

test('one unknown cost makes the totals missing, never $0 or a partial sum', () => {
  for (const costs of [[null], [1_000_000, null]]) {
    const spend = run(costs)
    assert.equal(spend.liveUsd, null)
    assert.equal(spend.costPerCorrectSuggestionUsd, null)
    assert.match(spend.missing, /no known cost/)
  }
})
