import { describe, expect, it } from 'vitest'
import { printHref, statementQueryParams } from '@/features/statements/api'

describe('financial statement parameters', () => {
  it('sends periodId for the balance sheet and a from/to range otherwise', () => {
    expect(statementQueryParams({ statement: 'BS', toPeriodId: 'p11', compare: 'PRIOR_YEAR' })).toEqual({ statement: 'BS', periodId: 'p11', compare: 'PRIOR_YEAR', lang: undefined })
    expect(statementQueryParams({ statement: 'PL', toPeriodId: 'p11' })).toMatchObject({ statement: 'PL', fromPeriodId: 'p11', toPeriodId: 'p11' })
    expect(statementQueryParams({ statement: 'CF', fromPeriodId: 'p10', toPeriodId: 'p11', compare: 'PRIOR_PERIOD' }).compare).toBeNull()
  })

  it('builds the print route with a language', () => {
    expect(printHref({ statement: 'BS', toPeriodId: 'p11' })).toBe('/app/print/financial-statements/BS?periodId=p11&lang=en')
    expect(printHref({ statement: 'PL', toPeriodId: 'p11', lang: 'ar' })).toContain('lang=ar')
  })
})
