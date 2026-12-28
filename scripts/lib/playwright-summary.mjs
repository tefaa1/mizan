#!/usr/bin/env node
// One-line summary of a Playwright JSON report for scripts/demo-gate.sh, plus a guard: when the tours folder holds spec
// files and none of them ran (for example because playwright.config.ts does not reach that folder), the gate fails
// instead of reporting a pass without its tours.
//   node scripts/lib/playwright-summary.mjs [report.json] [tours dir] [--all]
// With --all every spec file of the tours folder must have run, not just one.
// Prints the summary on stdout. Exit status: 0; 2 when the report is missing or unreadable; 3 when the tours did not run.
import fs from 'node:fs'
import path from 'node:path'

const [reportArg = 'e2e/artifacts/playwright-report.json', toursArg = 'e2e/tours'] = process.argv.slice(2).filter((arg) => arg !== '--all')
const needAll = process.argv.includes('--all')

let report
try {
  report = JSON.parse(fs.readFileSync(reportArg, 'utf8'))
} catch (error) {
  console.log(`no JSON report (${reportArg}: ${error.code ?? error.message})`)
  process.exit(2)
}

const stats = report.stats ?? {}
const count = (key) => (Number.isInteger(stats[key]) ? stats[key] : 0)
const passed = count('expected')
const failed = count('unexpected')
const flaky = count('flaky')
const skipped = count('skipped')
const total = passed + failed + flaky + skipped

// Spec files that ran, as absolute paths (suite files are relative to config.rootDir, the test directory).
const rootDir = report.config?.rootDir ?? path.dirname(path.resolve(reportArg))
const ran = new Set()
const visit = (suite) => {
  if (suite.file) ran.add(path.resolve(rootDir, suite.file))
  for (const child of suite.suites ?? []) visit(child)
}
for (const suite of report.suites ?? []) visit(suite)

const toursDir = path.resolve(toursArg)
const isSpec = (name) => /\.(spec|test)\.[cm]?[jt]sx?$/.test(name)
const listSpecs = (dir) => {
  if (!fs.existsSync(dir)) return []
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) return listSpecs(full)
    return isSpec(entry.name) ? [full] : []
  })
}
const inside = (file, dir) => {
  const relative = path.relative(dir, file)
  return relative !== '' && !relative.startsWith('..') && !path.isAbsolute(relative)
}
const tourSpecs = listSpecs(toursDir)
const toursRan = [...ran].filter((file) => inside(file, toursDir)).length
const toursNotRun = tourSpecs.filter((file) => !ran.has(file))

const parts = [`${passed}/${total} passed`]
if (failed) parts.push(`${failed} failed`)
if (flaky) parts.push(`${flaky} flaky`)
if (skipped) parts.push(`${skipped} skipped`)
parts.push(`${ran.size} spec files, ${toursRan} of ${tourSpecs.length} tour files`)
console.log(parts.join(', '))

if (total === 0) {
  console.error('playwright-summary: the report holds no tests')
  process.exit(2)
}
if (tourSpecs.length > 0 && toursRan === 0) {
  console.error(
    `playwright-summary: ${tourSpecs.length} spec file(s) in ${toursArg} did not run: ` +
      'e2e/playwright.config.ts must include that folder (testDir/testMatch)',
  )
  process.exit(3)
}
if (toursNotRun.length > 0) {
  const names = toursNotRun.map((file) => path.relative(process.cwd(), file).split(path.sep).join('/'))
  console.error(`playwright-summary: ${needAll ? '' : 'warning: '}these tour files did not run: ${names.join(', ')}`)
  if (needAll) process.exit(3)
}
