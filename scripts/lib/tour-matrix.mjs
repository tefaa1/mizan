#!/usr/bin/env node
// Adds one stack's tour results to e2e/artifacts/tour-matrix.json (r3.md 10; the Proof page's tour matrix).
//   node scripts/lib/tour-matrix.mjs <off|mock> <playwright-report.json> <ai-rows.json> <tour-matrix.json>
// ai-rows.json comes from scripts/assert-ai-silence.sh --json. Rows already in the matrix for the other mode are kept.
// aiControls is what the tours recorded (annotation `ai-controls`, e2e/support/ai.ts); aiCallRows is the whole stack's
// count, so every tour of one stack shows the same number. A value that was not measured is null.
// Exit status: 0; 1 when an off run saw an AI control; 2 when the report is unusable.
import { spawnSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'

const [mode, reportFile, rowsFile, outFile] = process.argv.slice(2)
if (!['off', 'mock'].includes(mode) || !outFile) {
  console.error('usage: tour-matrix.mjs <off|mock> <playwright-report.json> <ai-rows.json> <tour-matrix.json>')
  process.exit(2)
}
const readJson = (file) => {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'))
  } catch {
    return null
  }
}
const report = readJson(reportFile)
if (!report) {
  console.error(`tour-matrix: no readable report at ${reportFile}`)
  process.exit(2)
}
const aiCallRows = readJson(rowsFile)?.ai_call ?? null

const runs = new Map()
const visit = (suite) => {
  for (const spec of suite.specs ?? []) {
    const tour = /(?:^|[\\/])(r\d[a-z]?)-[^\\/]*\.spec\.ts$/.exec(spec.file ?? suite.file ?? '')?.[1]
    if (!tour) continue
    const run = runs.get(tour) ?? { tour, aiMode: mode, passed: 0, total: 0, aiCallRows, aiControls: null }
    runs.set(tour, run)
    for (const test of spec.tests ?? []) {
      run.total += 1
      if (test.status === 'expected') run.passed += 1
      for (const note of test.annotations ?? []) {
        if (note.type === 'ai-controls') run.aiControls = Math.max(run.aiControls ?? 0, Number(note.description))
      }
    }
  }
  for (const child of suite.suites ?? []) visit(child)
}
for (const suite of report.suites ?? []) visit(suite)
if (runs.size === 0) {
  console.error('tour-matrix: the report holds no tour')
  process.exit(2)
}

const git = (...args) => {
  const answer = spawnSync('git', args, { encoding: 'utf8' })
  return answer.status === 0 ? answer.stdout.trim() : null
}
const ownRepository = git('rev-parse', '--show-cdup') === ''
const previous = readJson(outFile)
const matrix = {
  stamp: {
    commit: (ownRepository && git('rev-parse', '--short=12', 'HEAD')) || 'uncommitted',
    date: new Date().toISOString(),
    os: `${os.version()} ${os.release()}`,
    cpuModel: os.cpus()[0]?.model?.trim() ?? null,
    cpus: os.cpus().length,
    memoryGb: Math.round((os.totalmem() / 2 ** 30) * 10) / 10,
  },
  runs: [...(previous?.runs ?? []).filter((run) => run.aiMode !== mode), ...runs.values()],
}
fs.mkdirSync(path.dirname(outFile), { recursive: true })
fs.writeFileSync(outFile, `${JSON.stringify(matrix, null, 2)}\n`)
for (const run of runs.values()) {
  console.log(`    ${run.tour} ${mode}: ${run.passed}/${run.total} passed, ${run.aiCallRows ?? 'unknown'} AI rows, ${run.aiControls ?? 'unknown'} AI controls`)
}
const seen = mode === 'off' ? [...runs.values()].filter((run) => run.aiControls > 0) : []
if (seen.length > 0) {
  console.error(`tour-matrix: AI controls rendered with AI off in: ${seen.map((run) => run.tour).join(', ')}`)
  process.exit(1)
}
