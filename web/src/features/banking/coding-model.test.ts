import { describe, expect, it } from 'vitest'
import { codedTotal, codingProblem } from './coding-model'

describe('bank line coding model', () => {
  it('sums net and VAT', () => {
    expect(codedTotal([{ accountId: 'a', netMinor: 10_000, vatMinor: 1_400 }, { accountId: 'b', netMinor: 600 }])).toBe(12_000)
  })

  it('needs a balanced coding for CODED and the counter account for transfers', () => {
    expect(codingProblem({ category: 'CODED', lines: [{ accountId: 'a', netMinor: 10_000, vatMinor: 1_400 }] }, -11_400)).toBeNull()
    expect(codingProblem({ category: 'CODED', lines: [{ accountId: 'a', netMinor: 10_000 }] }, -11_400)).toBe('balance')
    expect(codingProblem({ category: 'CODED', lines: [{ netMinor: 11_400 }] }, -11_400)).toBe('account')
    expect(codingProblem({ category: 'CARD_SETTLEMENT' }, -5_000)).toBe('card')
    expect(codingProblem({ category: 'CASH_WITHDRAWAL', cashMoneyAccountId: 'c' }, -5_000)).toBeNull()
    expect(codingProblem({}, 1)).toBe('category')
  })
})
