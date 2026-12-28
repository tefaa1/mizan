import type { components } from '@/api/schema'
import { api, isApiError } from '@/lib/api'

export type CredentialsRequest = components['schemas']['CredentialsRequest']
export type CredentialsResponse = components['schemas']['CredentialsResponse']

/** 403 `step_up_required` (r2a 6.1): the action needs a TOTP confirmation from the last 5 minutes. */
export function isStepUpRequired(error: unknown): boolean {
  return isApiError(error) && error.status === 403 && (error as { code?: string }).code === 'step_up_required'
}

/** POST /api/auth/credentials {purpose: STEP_UP, totpCode}: re-issues the session cookie with a fresh step-up. */
export function verifyStepUp(totpCode: string): Promise<CredentialsResponse> {
  const body: CredentialsRequest = { purpose: 'STEP_UP', totpCode: totpCode.trim() }
  return api.post<CredentialsResponse>('/api/auth/credentials', body)
}

/** Six digits, spaces allowed. */
export function isTotpCode(value: string): boolean {
  return /^\d{6}$/.test(value.replace(/\s/g, ''))
}

/**
 * Runs `action`; when the server answers `step_up_required`, asks `confirm` for a code, verifies it and runs the
 * action once more. `confirm` resolves null when the person cancels (the original error is rethrown).
 */
export async function withStepUp<T>(action: () => Promise<T>, confirm: () => Promise<string | null>): Promise<T> {
  try {
    return await action()
  } catch (error) {
    if (!isStepUpRequired(error)) throw error
    const code = await confirm()
    if (code === null) throw error
    await verifyStepUp(code.replace(/\s/g, ''))
    return action()
  }
}
