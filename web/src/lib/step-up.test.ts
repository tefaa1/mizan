import { afterEach, describe, expect, it, vi } from 'vitest'
import { isStepUpRequired, ProblemError, setStepUpHandler, withStepUp } from './api'

const stepUpProblem = () => new ProblemError({ status: 403, title: 'Step-up required', code: 'step_up_required', problem: { maxAgeSeconds: 300 } })

afterEach(() => setStepUpHandler(undefined))

describe('withStepUp', () => {
  it('recognises the step-up problem by code or type', () => {
    expect(isStepUpRequired(stepUpProblem())).toBe(true)
    expect(isStepUpRequired(new ProblemError({ status: 403, title: 'x', type: '/problems/step-up-required' }))).toBe(true)
    expect(isStepUpRequired(new ProblemError({ status: 403, title: 'x', code: 'amount_cap_exceeded' }))).toBe(false)
    expect(isStepUpRequired(new ProblemError({ status: 409, title: 'x', code: 'step_up_required' }))).toBe(false)
  })

  it('opens the dialog and retries the same command once after a valid code', async () => {
    const command = vi.fn<() => Promise<string>>().mockRejectedValueOnce(stepUpProblem()).mockResolvedValueOnce('released')
    const handler = vi.fn(async () => true)
    setStepUpHandler(handler)
    await expect(withStepUp(command)).resolves.toBe('released')
    expect(handler).toHaveBeenCalledTimes(1)
    expect(command).toHaveBeenCalledTimes(2)
  })

  it('rethrows the original problem when the user cancels', async () => {
    const problem = stepUpProblem()
    const command = vi.fn<() => Promise<string>>().mockRejectedValue(problem)
    setStepUpHandler(async () => false)
    await expect(withStepUp(command)).rejects.toBe(problem)
    expect(command).toHaveBeenCalledTimes(1)
  })

  it('does not retry a second step-up refusal, nor other problems', async () => {
    const command = vi.fn<() => Promise<string>>().mockRejectedValue(stepUpProblem())
    const handler = vi.fn(async () => true)
    setStepUpHandler(handler)
    await expect(withStepUp(command)).rejects.toMatchObject({ code: 'step_up_required' })
    expect(command).toHaveBeenCalledTimes(2)

    const other = vi.fn<() => Promise<string>>().mockRejectedValue(new ProblemError({ status: 409, title: 'x', code: 'segregation_of_duties' }))
    await expect(withStepUp(other)).rejects.toMatchObject({ code: 'segregation_of_duties' })
    expect(handler).toHaveBeenCalledTimes(1)
  })

  it('throws the problem as is when no shell registered a handler', async () => {
    const command = vi.fn<() => Promise<string>>().mockRejectedValue(stepUpProblem())
    await expect(withStepUp(command)).rejects.toMatchObject({ status: 403 })
    expect(command).toHaveBeenCalledTimes(1)
  })
})
