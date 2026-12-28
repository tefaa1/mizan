/**
 * Where the stack under test answers. Default: the compose web service (nginx serving the SPA and proxying /api), the
 * same origin the browser uses, so cookies, CSRF and SSE behave exactly as in the demo.
 */
export const BASE_URL = (process.env.MIZAN_BASE_URL ?? 'http://localhost:3002').replace(/\/+$/, '')

/** Upper bound for work that runs in background jobs (file pipeline, posting worker, matching, detectors). */
export const JOB_TIMEOUT_MS = 90_000

/** How often polling helpers ask the API again while they wait for a job. */
export const POLL_INTERVALS_MS = [250, 500, 1_000, 2_000]
