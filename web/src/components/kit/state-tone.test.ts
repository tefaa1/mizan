import { describe, expect, it } from 'vitest'
import { stateTone } from '@/components/kit/state-tone'

describe('stateTone', () => {
  it('reads common states and never guesses an unknown one', () => {
    expect(stateTone('PAID')).toBe('positive')
    expect(stateTone('REJECTED')).toBe('negative')
    expect(stateTone('PENDING_APPROVAL')).toBe('progress')
    expect(stateTone('INACTIVE')).toBe('neutral')
    expect(stateTone('DRAFT')).toBe('neutral')
    expect(stateTone(undefined)).toBe('neutral')
  })
})
