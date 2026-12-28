#!/usr/bin/env node
// Builds web/public/proof/proof.json, the only data source of the Proof page (SPEC 8.1), from the stamped artifacts of
// the last build. It never invents a number: when an artifact is missing or unreadable, the values it would give are
// null and the section gains a "missing" note that says what was not found.
//
// Inputs (from the repository root):
//   backend/target/surefire-reports/TEST-*.xml       backend unit tests: tests, failures, errors, skipped attributes
//   backend/target/failsafe-reports/TEST-*.xml       backend integration tests (Testcontainers), same attributes
//   web/target/vitest-report.json                    web unit tests (vitest --reporter=json)
//   e2e/artifacts/playwright-report.json             Playwright, e2e/tests and e2e/tours (scripts/demo-gate.sh)
//   backend/target/artifacts/rls-coverage.json       RowLevelSecurityIT
//   backend/target/artifacts/invariants-seed.json    SeedStoryIT: ledger.fn_invariant_report() on the seed tenant
//   backend/target/artifacts/spike-<a|b|c|d>*.json   the day-1 spikes (scripts/spikes.sh); the newest file per spike
//   the R3 artifacts (tour matrix, benchmarks, detectors, evals): see proof-r3.mjs; an unstamped one fails the script
//
// Output shape: SPEC 8.1, plus these additive fields: every tests entry also has failed, skipped and source (tours also
// flaky); the stamp has dirty (uncommitted changes) when the repository has a commit; any object whose values are null
// because an input is missing has "missing": "<reason>".
//
//   node scripts/lib/proof-artifacts.mjs                 writes web/public/proof/proof.json
//   node scripts/lib/proof-artifacts.mjs --stdout        prints the JSON instead (dry run)
//   node scripts/lib/proof-artifacts.mjs --out FILE      writes FILE instead
//   node scripts/lib/proof-artifacts.mjs --strict        exits 1 when any input is missing
//   node scripts/lib/proof-artifacts.mjs --spikes [--artifacts DIR]   prints the spike summary only, writes nothing
//   node scripts/lib/proof-artifacts.mjs --bench RAW --out FILE [--contended]   stamps one bench run (scripts/bench.sh)
// The human summary goes to stderr.
import { execFileSync, spawnSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { assembleBench, r3Sections } from './proof-r3.mjs'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const at = (...parts) => path.join(ROOT, ...parts)
const show = (file) => {
  const relative = path.relative(ROOT, file)
  return (relative.startsWith('..') ? file : relative).split(path.sep).join('/')
}
// The machine's JDK 25 (_shared/STACK_NOTES.md); JAVA_HOME wins when it is set.
const JDK25_WINDOWS = 'C:/Program Files/Java/jdk-25.0.4.1'

const SPIKES = [
  { id: 'a', name: 'Set-based posting', target: '>= 5,000 postings/s', unit: 'postings/s', artifact: 'spike-a-posting.json' },
  { id: 'b', name: 'Seed build and clone', target: 'clone <= 10 s', unit: 's', artifact: 'spike-b-clone.json' },
  {
    id: 'c',
    name: 'Hard layout through its mapped template',
    target: 'parses and passes the oracle',
    unit: null,
    artifact: 'spike-c-hard-layout.json',
  },
  {
    id: 'd',
    name: 'Subset-sum at the candidate cap',
    target: '<= 200 ms and agrees with brute force',
    unit: 'ms',
    artifact: 'spike-d-subset-sum.json',
  },
]

// ---- arguments -------------------------------------------------------------------------------------------------------
const options = { out: at('web', 'public', 'proof', 'proof.json'), stdout: false, strict: false, spikes: false, bench: null, contended: false }
let artifactsDir = at('backend', 'target', 'artifacts')
const argv = process.argv.slice(2)
for (let i = 0; i < argv.length; i++) {
  const arg = argv[i]
  if (arg === '--stdout') options.stdout = true
  else if (arg === '--strict') options.strict = true
  else if (arg === '--spikes') options.spikes = true
  else if (arg === '--contended') options.contended = true
  else if (arg === '--bench' && argv[i + 1]) options.bench = path.resolve(argv[++i])
  else if (arg === '--out' && argv[i + 1]) options.out = path.resolve(argv[++i])
  else if (arg === '--artifacts' && argv[i + 1]) artifactsDir = path.resolve(argv[++i])
  else {
    console.error(`proof-artifacts: unknown argument ${arg}`)
    process.exit(2)
  }
}

// ---- readers ---------------------------------------------------------------------------------------------------------
function readJson(file) {
  if (!fs.existsSync(file)) return { missing: `${show(file)} not found` }
  try {
    return { value: JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '')) }
  } catch (error) {
    return { missing: `${show(file)} is not valid JSON (${error.message})` }
  }
}

const int = (value) => (Number.isInteger(value) ? value : null)

/** Sums the testsuite attributes of Surefire or Failsafe XML reports (failsafe-summary.xml is not a TEST-* file). */
function junitCounts(dir) {
  const source = `${show(dir)}/TEST-*.xml`
  const none = { passed: null, total: null, failed: null, skipped: null, source }
  if (!fs.existsSync(dir)) return { ...none, missing: `${show(dir)} not found` }
  const files = fs.readdirSync(dir).filter((name) => /^TEST-(?!app\.mizan\.bench\.ProofBench).*\.xml$/.test(name)).sort()
  if (files.length === 0) return { ...none, missing: `no TEST-*.xml in ${show(dir)}` }
  let tests = 0
  let failures = 0
  let errors = 0
  let skipped = 0
  for (const name of files) {
    const xml = fs.readFileSync(path.join(dir, name), 'utf8')
    const suites = [...xml.matchAll(/<testsuite\s([^>]*)>/g)]
    if (suites.length === 0) return { ...none, missing: `${show(dir)}/${name} has no <testsuite> element` }
    for (const [, attributes] of suites) {
      const attribute = (key) => {
        const match = attributes.match(new RegExp(`(?:^|\\s)${key}="(\\d+)"`))
        return match ? Number(match[1]) : null
      }
      const count = attribute('tests')
      if (count === null) return { ...none, missing: `${show(dir)}/${name}: <testsuite> has no tests attribute` }
      tests += count
      failures += attribute('failures') ?? 0
      errors += attribute('errors') ?? 0
      skipped += attribute('skipped') ?? 0
    }
  }
  const failed = failures + errors
  return { passed: tests - failed - skipped, total: tests, failed, skipped, source: `${source} (${files.length} files)` }
}

function vitestCounts(file) {
  const source = show(file)
  const none = { passed: null, total: null, failed: null, skipped: null, source }
  const json = readJson(file)
  if (json.missing) return { ...none, missing: json.missing }
  const report = json.value
  const total = int(report.numTotalTests)
  const passed = int(report.numPassedTests)
  if (total === null || passed === null) {
    return { ...none, missing: `${source} has no numTotalTests/numPassedTests (not a vitest JSON report)` }
  }
  const skipped = (int(report.numPendingTests) ?? 0) + (int(report.numTodoTests) ?? 0)
  const failed = int(report.numFailedTests) ?? total - passed - skipped
  return { passed, total, failed, skipped, source }
}

function playwrightCounts(file) {
  const none = { passed: null, total: null, failed: null, skipped: null, flaky: null, source: show(file) }
  const json = readJson(file)
  if (json.missing) return { ...none, missing: json.missing }
  const stats = json.value.stats
  if (!stats || int(stats.expected) === null || int(stats.unexpected) === null) {
    return { ...none, missing: `${show(file)} has no stats (not a Playwright JSON report)` }
  }
  const projects = new Set()
  const visit = (suite) => {
    for (const spec of suite.specs ?? []) for (const test of spec.tests ?? []) projects.add(test.projectName)
    for (const child of suite.suites ?? []) visit(child)
  }
  for (const suite of json.value.suites ?? []) visit(suite)
  const passed = stats.expected
  const failed = stats.unexpected
  const flaky = int(stats.flaky) ?? 0
  const skipped = int(stats.skipped) ?? 0
  const project = [...projects].filter(Boolean).sort().join(', ') || 'unknown'
  return {
    passed,
    total: passed + failed + flaky + skipped,
    failed,
    skipped,
    flaky,
    source: `${show(file)} (Playwright project ${project}; e2e/tests and e2e/tours)`,
  }
}

function rlsSection() {
  const file = path.join(artifactsDir, 'rls-coverage.json')
  const none = { source: 'rls-coverage.json', readable: null, covered: null, exceptions: null, uncovered: null }
  const json = readJson(file)
  if (json.missing) return { ...none, missing: json.missing }
  const report = json.value
  const shapeOk =
    report && typeof report.readable === 'object' && report.readable !== null && int(report.covered) !== null &&
    Array.isArray(report.exceptions) && Array.isArray(report.uncovered)
  if (!shapeOk) return { ...none, missing: `${show(file)}: expected readable, covered, exceptions and uncovered` }
  const kinds = ['table', 'partition', 'view', 'matview', 'foreign']
  return {
    source: 'rls-coverage.json',
    readable: Object.fromEntries(kinds.map((kind) => [kind, int(report.readable[kind])])),
    covered: report.covered,
    exceptions: report.exceptions.map((entry) => ({ relation: entry?.relation ?? null, reason: entry?.reason ?? null })),
    uncovered: report.uncovered,
  }
}

/**
 * Accepts the rows of ledger.fn_invariant_report() (check_id, description, violations) or of GET /api/invariants
 * (check, description, violations), as the root array or under checks/rows/results/invariants/report. Rows of several
 * tenants are summed per check.
 */
function invariantsSection() {
  const file = path.join(artifactsDir, 'invariants-seed.json')
  const source = 'seed tenant, after the build (artifact invariants-seed.json)'
  const json = readJson(file)
  if (json.missing) return { source, checks: null, missing: json.missing }
  const value = json.value
  const rows = Array.isArray(value)
    ? value
    : ['checks', 'rows', 'results', 'invariants', 'report'].map((key) => value?.[key]).find(Array.isArray)
  if (!rows) return { source, checks: null, missing: `${show(file)}: no array of checks found` }
  const checks = new Map()
  for (const row of rows) {
    const id = row?.id ?? row?.check ?? row?.checkId ?? row?.check_id
    const raw = row?.violations
    const violations =
      Number.isInteger(raw) ? raw : typeof raw === 'string' && /^\d+$/.test(raw) ? Number(raw) : null
    if (typeof id !== 'string' || violations === null) {
      return { source, checks: null, missing: `${show(file)}: a row lacks a check id or a whole violations count` }
    }
    const previous = checks.get(id)
    checks.set(id, {
      id,
      label: previous?.label ?? row.label ?? row.description ?? id,
      violations: (previous?.violations ?? 0) + violations,
    })
  }
  if (checks.size === 0) return { source, checks: null, missing: `${show(file)} has no rows` }
  return { source, checks: [...checks.values()] }
}

function spikeEntry(spike) {
  const pattern = new RegExp(`^spike-${spike.id}([-_.][^/\\\\]*)?\\.json$`)
  const files = fs.existsSync(artifactsDir) ? fs.readdirSync(artifactsDir).filter((name) => pattern.test(name)) : []
  const entry = { id: spike.id, name: spike.name, target: spike.target, measured: null, unit: spike.unit, pass: null }
  if (files.length === 0) {
    return { ...entry, artifact: spike.artifact, missing: `no spike-${spike.id}*.json in ${show(artifactsDir)}` }
  }
  const newest = files
    .map((name) => ({ name, mtime: fs.statSync(path.join(artifactsDir, name)).mtimeMs }))
    .sort((a, b) => b.mtime - a.mtime)[0].name
  const json = readJson(path.join(artifactsDir, newest))
  if (json.missing) return { ...entry, artifact: newest, missing: json.missing }
  const value = json.value ?? {}
  const text = (candidate, fallback) => (typeof candidate === 'string' && candidate.trim() ? candidate : fallback)
  const derived = derivedSpikeResult(spike.id, value)
  const measured = ['number', 'string', 'boolean'].includes(typeof value.measured) ? value.measured : derived.measured
  const pass = typeof value.pass === 'boolean' ? value.pass : typeof value.passed === 'boolean' ? value.passed : derived.pass
  const result = {
    id: spike.id,
    name: text(value.name, spike.name),
    target: text(value.target, spike.target),
    measured,
    unit: text(value.unit, spike.unit),
    pass,
    artifact: newest,
  }
  const absent = [measured === null && 'measured', pass === null && 'pass'].filter(Boolean)
  if (absent.length > 0) result.missing = `${newest} has no ${absent.join(' or ')} field`
  return result
}

/**
 * The measured value and verdict of a spike artifact that predates the generic `measured`/`pass` fields, read from
 * the fields its test writes (SpikePostingIT, NileHardLayoutSpikeTest, SpikeDSubsetSumTest). Null when absent.
 */
function derivedSpikeResult(id, value) {
  const num = (candidate) => (typeof candidate === 'number' ? candidate : null)
  const bool = (candidate) => (typeof candidate === 'boolean' ? candidate : null)
  switch (id) {
    case 'a':
      return { measured: num(value.postingsPerSecond), pass: bool(value.meetsTarget) }
    case 'c':
      return {
        measured: typeof value.oracleOutcome === 'string' ? value.oracleOutcome : null,
        pass: typeof value.oracleOutcome === 'string' ? value.oracleOutcome === 'VERIFIED' && value.rowErrors === 0 : null,
      }
    case 'd': {
      const max = num(value.maxMs)
      const agrees = typeof value.bruteForceCases === 'number' && value.bruteForceAgreement === value.bruteForceCases
      return { measured: max, pass: max === null ? null : max <= 200 && agrees && value.incompleteWithinBudget === 0 }
    }
    default:
      return { measured: null, pass: null }
  }
}

// ---- stamp -----------------------------------------------------------------------------------------------------------
function git(args) {
  return execFileSync('git', args, { cwd: ROOT, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
}

function commit() {
  try {
    // A parent folder's repository does not count: the top level must be this repository's root.
    const top = path.resolve(git(['rev-parse', '--show-toplevel']))
    const same = process.platform === 'win32' ? top.toLowerCase() === ROOT.toLowerCase() : top === ROOT
    if (!same) return { commit: 'uncommitted' }
    const hash = git(['rev-parse', '--verify', '--short=12', 'HEAD'])
    return { commit: hash, dirty: git(['status', '--porcelain']).length > 0 }
  } catch {
    return { commit: 'uncommitted' } // not a repository, or no commit yet
  }
}

function osName() {
  if (process.platform === 'win32') return `${os.version()} ${os.release()}`.trim()
  if (process.platform === 'linux') {
    try {
      const match = fs.readFileSync('/etc/os-release', 'utf8').match(/^PRETTY_NAME="?([^"\n]+)"?$/m)
      if (match) return match[1]
    } catch {
      // fall through
    }
  }
  if (process.platform === 'darwin') {
    try {
      return `macOS ${execFileSync('sw_vers', ['-productVersion'], { encoding: 'utf8' }).trim()}`
    } catch {
      // fall through
    }
  }
  return `${os.type()} ${os.release()}`
}

function javaVersion() {
  const exe = process.platform === 'win32' ? 'java.exe' : 'java'
  const candidates = []
  if (process.env.JAVA_HOME) candidates.push(path.join(process.env.JAVA_HOME, 'bin', exe))
  if (process.platform === 'win32') candidates.push(path.join(JDK25_WINDOWS, 'bin', exe))
  const command = candidates.find((candidate) => fs.existsSync(candidate)) ?? 'java'
  const result = spawnSync(command, ['-version'], { encoding: 'utf8' })
  if (result.error) return { missing: `${command} -version failed (${result.error.code ?? result.error.message})` }
  const match = `${result.stderr ?? ''}${result.stdout ?? ''}`.match(/version "([^"]+)"/)
  return match ? { version: match[1], command } : { missing: `${command} -version printed no version` }
}

function stamp() {
  const java = javaVersion()
  const result = {
    generated: true,
    ...commit(),
    date: new Date().toISOString().replace(/\.\d{3}Z$/, 'Z'),
    os: osName(),
    cpus: typeof os.availableParallelism === 'function' ? os.availableParallelism() : os.cpus().length,
    memoryGb: Math.round((os.totalmem() / 2 ** 30) * 10) / 10,
    java: java.version ?? null,
    node: process.versions.node, // the node running this script, i.e. what `node --version` prints
  }
  if (java.missing) result.missing = java.missing
  return { stamp: result, javaCommand: java.command }
}

// ---- main ------------------------------------------------------------------------------------------------------------
if (options.bench) {
  const raw = readJson(options.bench)
  if (raw.missing) {
    console.error(`proof-artifacts: ${raw.missing}`)
    process.exit(1)
  }
  const machine = { ...stamp().stamp, cpuModel: os.cpus()[0]?.model?.trim() ?? null }
  fs.mkdirSync(path.dirname(options.out), { recursive: true })
  fs.writeFileSync(options.out, `${JSON.stringify(assembleBench(raw.value, machine, !options.contended), null, 2)}\n`)
  console.error(`proof-artifacts: wrote ${show(options.out)}`)
  process.exit(0)
}

const spikes = SPIKES.map(spikeEntry)
const spikeLine = (s) =>
  s.missing && s.measured === null
    ? `  spike ${s.id}  ${s.name}: missing (${s.missing})`
    : `  spike ${s.id}  ${s.name}: measured ${s.measured}${s.unit ? ` ${s.unit}` : ''}, target ${s.target}, ` +
      `${s.pass === null ? 'pass unknown' : s.pass ? 'PASS' : 'MISS'} [${s.artifact}]` +
      (s.missing ? ` (${s.missing})` : '')

if (options.spikes) {
  for (const spike of spikes) console.log(spikeLine(spike))
  process.exit(0)
}

const { stamp: proofStamp, javaCommand } = stamp()
const r3 = r3Sections({ root: ROOT, artifactsDir, readJson, show })
const proof = {
  stamp: proofStamp,
  invariants: invariantsSection(),
  rls: rlsSection(),
  tests: {
    backendUnit: junitCounts(at('backend', 'target', 'surefire-reports')),
    backendIntegration: junitCounts(at('backend', 'target', 'failsafe-reports')),
    webUnit: vitestCounts(at('web', 'target', 'vitest-report.json')),
    tours: playwrightCounts(at('e2e', 'artifacts', 'playwright-report.json')),
  },
  spikes,
  ...r3.sections,
}

// Human summary (stderr, so that --stdout prints only JSON).
const s = proof.stamp
const log = (line) => console.error(line)
log(
  `proof-artifacts: stamp ${s.commit}${s.dirty ? ' (uncommitted changes)' : ''}, ${s.date}, ${s.os}, ${s.cpus} cpus, ` +
    `${s.memoryGb} GB, java ${s.java ?? 'missing'}${javaCommand ? ` (${javaCommand})` : ''}, node ${s.node}`,
)
const inv = proof.invariants
log(
  inv.missing
    ? `  invariants  missing (${inv.missing})`
    : `  invariants  ${inv.checks.length} checks, ${inv.checks.filter((c) => c.violations !== 0).length} with violations`,
)
const rls = proof.rls
log(
  rls.missing
    ? `  rls         missing (${rls.missing})`
    : `  rls         ${rls.covered} covered, ${rls.exceptions.length} exceptions, ${rls.uncovered.length} uncovered ` +
        `(readable: ${Object.entries(rls.readable).map(([k, v]) => `${k} ${v}`).join(', ')})`,
)
for (const [key, t] of Object.entries(proof.tests)) {
  log(
    t.missing
      ? `  ${key.padEnd(18)} missing (${t.missing})`
      : `  ${key.padEnd(18)} ${t.passed}/${t.total} passed, ${t.failed} failed, ${t.skipped} skipped [${t.source}]`,
  )
}
for (const spike of spikes) log(spikeLine(spike))
for (const [key, part] of Object.entries({ ...r3.sections, evalReplay: r3.sections.aiEvals.replay })) {
  log(`  ${key.padEnd(18)} ${part.missing ? `missing (${part.missing})` : `[${part.source ?? 'eval/results/*.json'}]`}`)
}
if (r3.problems.length > 0) {
  for (const problem of r3.problems) console.error(`proof-artifacts: ${problem}`)
  process.exit(1)
}

// Benchmarks, the rush and the backtest are committed long runs: their absence is shown, not counted here.
const missingCount = [
  proof.stamp,
  proof.invariants,
  proof.rls,
  ...Object.values(proof.tests),
  ...proof.spikes,
  proof.tourMatrix,
  proof.detectors,
  proof.aiEvals.replay,
].filter((part) => part.missing).length
const json = `${JSON.stringify(proof, null, 2)}\n`
if (options.stdout) {
  process.stdout.write(json)
  log(`proof-artifacts: dry run, nothing written; ${missingCount} of 14 inputs missing`)
} else {
  fs.mkdirSync(path.dirname(options.out), { recursive: true })
  fs.writeFileSync(options.out, json)
  log(`proof-artifacts: wrote ${show(options.out)}; ${missingCount} of 14 inputs missing`)
}
if (options.strict && missingCount > 0) process.exit(1)
