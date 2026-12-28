import { describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/lib/api'
import { applyServerErrors, hasPath, SERVER_ROOT_ERROR, toFieldPath } from './server-errors'

function fakeForm(values: Record<string, unknown>) {
  return { getValues: () => values, setError: vi.fn() }
}

describe('toFieldPath / hasPath', () => {
  it('converts bean validation paths', () => {
    expect(toFieldPath('lines[0].qty')).toBe('lines.0.qty')
    expect(toFieldPath('name')).toBe('name')
  })

  it('finds existing paths, including undefined values', () => {
    const values = { name: undefined, lines: [{ qty: 1 }] }
    expect(hasPath(values, 'name')).toBe(true)
    expect(hasPath(values, 'lines.0.qty')).toBe(true)
    expect(hasPath(values, 'lines.1.qty')).toBe(false)
    expect(hasPath(values, 'missing')).toBe(false)
  })
})

describe('applyServerErrors', () => {
  it('puts field errors on their fields and focuses the first', () => {
    const form = fakeForm({ hours: 1, note: '' })
    const error = new ApiError({
      status: 400,
      title: 'Validation failed',
      errors: [
        { field: 'hours', message: 'must be at most 720' },
        { field: 'note', message: 'too long' },
      ],
    })
    expect(applyServerErrors(form, error)).toBe(2)
    expect(form.setError).toHaveBeenNthCalledWith(1, 'hours', { type: 'server', message: 'must be at most 720' }, { shouldFocus: true })
    expect(form.setError).toHaveBeenNthCalledWith(2, 'note', { type: 'server', message: 'too long' }, { shouldFocus: false })
    expect(form.setError).toHaveBeenCalledTimes(2)
  })

  it('reports unknown fields and non-validation problems at form level', () => {
    const form = fakeForm({ hours: 1 })
    applyServerErrors(form, new ApiError({ status: 400, title: 'Validation failed', errors: [{ field: 'tenantId', message: 'unknown' }] }))
    expect(form.setError).toHaveBeenCalledWith(SERVER_ROOT_ERROR, { type: '400', message: 'Validation failed\ntenantId: unknown' })

    const conflict = fakeForm({ hours: 1 })
    applyServerErrors(conflict, new ApiError({ status: 409, title: 'Conflict', detail: 'Someone else changed this order.' }))
    expect(conflict.setError).toHaveBeenCalledWith(SERVER_ROOT_ERROR, { type: '409', message: 'Someone else changed this order.' })
  })

  it('honours an explicit field map', () => {
    const form = fakeForm({ deliveryDate: '' })
    applyServerErrors(form, new ApiError({ status: 422, title: 'Invalid', errors: [{ field: 'delivery_date', message: 'in the past' }] }), {
      delivery_date: 'deliveryDate',
    })
    expect(form.setError).toHaveBeenCalledWith('deliveryDate', { type: 'server', message: 'in the past' }, { shouldFocus: true })
  })
})
