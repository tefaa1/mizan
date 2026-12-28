import { describe, expect, it, vi } from 'vitest'
import { isTotpCode, withStepUp } from '@/features/auth/stepUp'
import { problemToError } from '@/lib/api'

vi.mock('@/lib/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/lib/api')>()
  return { ...actual, api: { ...actual.api, post: vi.fn(async () => ({ purpose: 'STEP_UP' })) } }
})

describe('step-up', () => {
  it('accepts six digits only', () => {
    expect(isTotpCode('123 456')).toBe(true)
    expect(isTotpCode('12345')).toBe(false)
    expect(isTotpCode('abcdef')).toBe(false)
  })

  it('asks for a code and retries once after step_up_required', async () => {
    const stepUp = problemToError(403, { status: 403, code: 'step_up_required', title: 'Step-up required' })
    const action = vi.fn().mockRejectedValueOnce(stepUp).mockResolvedValueOnce('done')
    const confirm = vi.fn(async () => '123456')

    await expect(withStepUp(action, confirm)).resolves.toBe('done')
    expect(confirm).toHaveBeenCalledOnce()
    expect(action).toHaveBeenCalledTimes(2)
  })

  it('rethrows other errors and cancelled prompts', async () => {
    const other = problemToError(409, { status: 409, code: 'segregation_of_duties' })
    await expect(withStepUp(() => Promise.reject(other), async () => '123456')).rejects.toBe(other)
    const stepUp = problemToError(403, { status: 403, code: 'step_up_required' })
    await expect(withStepUp(() => Promise.reject(stepUp), async () => null)).rejects.toBe(stepUp)
  })
})
