import type { MizanApi } from './api'
import type { ClockView } from './contracts'

/** The demo clock of the signed-in sandbox (`GET /api/demo/clock`; any signed-in persona). */
export function getClock(mz: MizanApi): Promise<ClockView> {
  return mz.get<ClockView>('/api/demo/clock')
}

/**
 * Moves the sandbox's business date forward by `businessDays` (1..30) on the entity's calendar through
 * `POST /api/demo/clock/advance`, and returns the new clock. Needs `demo:clock`, which only the admin persona holds:
 * switch to `admin` first (the API answers 403 otherwise). Detectors that run on the demo clock (claim windows) run
 * after the advance; wait for their effects with `eventually`.
 */
export async function advanceClock(mz: MizanApi, businessDays: number): Promise<ClockView> {
  if (!Number.isInteger(businessDays) || businessDays < 1 || businessDays > 30) {
    throw new RangeError(`businessDays must be an integer from 1 to 30: ${businessDays}`)
  }
  return mz.post<ClockView>('/api/demo/clock/advance', { businessDays })
}
