import { expect, test } from '@playwright/test'
import { quoteETag, unquoteETag, withQuery } from '../support/api'
import { addBusinessDays, businessDaysBetween, isBusinessDay } from '../support/calendar'
import { csvCellsSafe, csvRecords, parseCsv } from '../support/csv'
import { formatAmount, formatInputAmount, formatMoney, parseMoney, sumMinor } from '../support/money'

// The tours compare UI figures and downloaded files with the API through these helpers, so they are pinned here.
// No browser: these tests use no page fixture.

test.describe('support helpers', () => {
  test('parseMoney reads rendered amounts exactly, in minor units', () => {
    expect(parseMoney('EGP 1,250.50')).toEqual({ minor: 125_050, currency: 'EGP' })
    expect(parseMoney('EGP−1,250.50')).toEqual({ minor: -125_050, currency: 'EGP' }) // <Money> spans read together
    expect(parseMoney('(1,250.50)').minor).toBe(-125_050)
    expect(parseMoney('-0.05').minor).toBe(-5)
    expect(parseMoney('+3.00').minor).toBe(300)
    expect(parseMoney('1,250.50 EGP').minor).toBe(125_050)
    expect(parseMoney('EGP 1 250.50').minor).toBe(125_050)
    expect(parseMoney('١٬٢٥٠٫٥٠').minor).toBe(125_050) // Arabic-Indic
    expect(parseMoney('KWD 1,234.567')).toEqual({ minor: 1_234_567, currency: 'KWD' })
    expect(parseMoney('EGP 9,007,199,254,740.99').minor).toBe(900_719_925_474_099)
  })

  test('parseMoney refuses text that is not exactly one amount', () => {
    expect(() => parseMoney('Total EGP 5.00')).toThrow(/single amount/)
    expect(() => parseMoney('EGP 1.00 USD 2.00')).toThrow(/currency/)
    expect(() => parseMoney('EGP 1.234')).toThrow(/decimals/)
    expect(() => parseMoney('EGP 1,25,0.00')).toThrow(/grouping/)
    expect(() => parseMoney('-(5.00)')).toThrow()
  })

  test('formatting matches the web (en-GB grouping, U+2212 minus)', () => {
    expect(formatMoney(125_050)).toBe('EGP 1,250.50')
    expect(formatMoney(-125_050)).toBe('EGP −1,250.50')
    expect(formatAmount(300, 'EGP', 'always')).toBe('+3.00')
    expect(formatAmount(5)).toBe('0.05')
    expect(formatInputAmount(-125_050)).toBe('-1250.50')
    expect(sumMinor([125_050, -50, 0])).toBe(125_000)
  })

  test('csvCellsSafe reports unescaped formula cells, quoted or not', () => {
    const text = [
      '﻿AWB,Note,Amount',
      'SWF1,"=HYPERLINK(""http://x"")",100.00',
      "SWF2,'=SUM(A1),-5.00",
      'SWF3,"line one\nline two",@cmd',
      '+SWF4,ok,12',
    ].join('\r\n')
    expect(csvCellsSafe(text).map((cell) => `${cell.row}:${cell.header}:${cell.value}`)).toEqual([
      '2:Note:=HYPERLINK("http://x")',
      '3:Amount:-5.00',
      '4:Amount:@cmd',
      '5:AWB:+SWF4',
    ])
    expect(csvCellsSafe(text, { allowPlainNumbers: true }).map((cell) => cell.value)).toEqual(['=HYPERLINK("http://x")', '@cmd', '+SWF4'])
    expect(csvCellsSafe("AWB,Note\nSWF1,'=1+1\n")).toEqual([])
  })

  test('parseCsv handles RFC 4180 quoting, a BOM and the delimiter', () => {
    expect(parseCsv('﻿a,b\r\n"x,""y""",2\n')).toEqual([['a', 'b'], ['x,"y"', '2']])
    expect(csvRecords('code;amount\n1200;10\n')).toEqual([{ code: '1200', amount: '10' }])
    expect(() => parseCsv('a,"open')).toThrow(/quoted field/)
  })

  test('business days follow the seeded EG calendar', () => {
    expect(addBusinessDays('2026-11-30', 2)).toBe('2026-12-02') // the seed's business date
    expect(addBusinessDays('2026-12-02', 10)).toBe('2026-12-16') // R1 step 12
    expect(businessDaysBetween('2026-12-02', '2026-12-16')).toBe(10)
    expect(businessDaysBetween('2026-12-16', '2026-12-02')).toBe(-10)
    expect(isBusinessDay('2026-12-04')).toBe(false) // Friday
    expect(isBusinessDay('2026-12-05')).toBe(false) // Saturday
    expect(isBusinessDay('2026-10-06')).toBe(false) // Armed Forces Day
    expect(addBusinessDays('2026-10-05', 1)).toBe('2026-10-07')
    expect(() => addBusinessDays('2026-02-30', 1)).toThrow(/calendar date/)
  })

  test('request helpers quote versions and build queries', () => {
    expect(quoteETag(3)).toBe('"3"')
    expect(quoteETag('W/"3"')).toBe('W/"3"')
    expect(unquoteETag('"7"')).toBe('7')
    expect(withQuery('/api/exceptions', { type: 'FEE_OVERCHARGE', claimId: null, ids: ['a', 'b'] })).toBe(
      '/api/exceptions?type=FEE_OVERCHARGE&ids=a&ids=b',
    )
  })
})
