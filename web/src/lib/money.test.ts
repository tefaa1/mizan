import { describe, expect, it } from 'vitest'
import {
  currencyDigits,
  formatMoney,
  MINUS,
  minorToDecimalString,
  minorToInputString,
  moneyParts,
  moneySpeech,
  parseMoneyToMinor,
  sumMinor,
} from './money'

/** Intl may use narrow or regular no-break spaces; compare with plain spaces. */
const plain = (text: string) => text.replace(/[  ]/g, ' ')

describe('currency minor units', () => {
  it('follows the backend table: EGP/SAR/USD 2, KWD/BHD/OMR 3', () => {
    expect(['EGP', 'SAR', 'USD'].map(currencyDigits)).toEqual([2, 2, 2])
    expect(['KWD', 'BHD', 'OMR'].map(currencyDigits)).toEqual([3, 3, 3])
    expect(currencyDigits('egp')).toBe(2)
    expect(currencyDigits('JPY')).toBe(0)
    expect(currencyDigits('NOT-A-CODE')).toBe(2)
  })
})

describe('exact decimals', () => {
  it('converts minor units without floats', () => {
    expect(minorToDecimalString(123456, 2)).toBe('1234.56')
    expect(minorToDecimalString(5, 2)).toBe('0.05')
    expect(minorToDecimalString(-5, 3)).toBe('-0.005')
    expect(minorToDecimalString(7, 0)).toBe('7')
    expect(minorToDecimalString('900719925474099312', 2)).toBe('9007199254740993.12')
    expect(minorToDecimalString(10n ** 20n, 2)).toBe('1000000000000000000.00')
  })

  it('rejects amounts that are not integers of minor units', () => {
    expect(() => minorToDecimalString('12.5', 2)).toThrow(RangeError)
    expect(() => minorToDecimalString(12.5, 2)).toThrow(RangeError)
    expect(() => minorToDecimalString(Number.NaN, 2)).toThrow(RangeError)
  })

  it('sums exactly, beyond 2^53', () => {
    expect(sumMinor([9007199254740993n, 1, '-2'])).toBe(9007199254740992n)
  })
})

describe('formatMoney', () => {
  it('formats with the code and the currency’s own decimals', () => {
    expect(plain(formatMoney(125000, 'EGP'))).toBe('EGP 1,250.00')
    expect(plain(formatMoney(1234567, 'KWD'))).toBe('KWD 1,234.567')
    expect(plain(formatMoney(500, 'BHD'))).toBe('BHD 0.500')
    expect(plain(formatMoney(99, 'USD'))).toBe('USD 0.99')
    expect(plain(formatMoney(0, 'SAR'))).toBe('SAR 0.00')
  })

  it('shows negatives with a real minus sign, never by colour alone', () => {
    expect(plain(formatMoney(-125050, 'EGP'))).toBe(`EGP ${MINUS}1,250.50`)
    expect(formatMoney(-50, 'SAR', { display: 'none' })).toBe(`${MINUS}0.50`)
    expect(formatMoney(-50, 'SAR', { display: 'none' })).not.toContain('-')
  })

  it('signs deltas on request', () => {
    expect(formatMoney(1500, 'EGP', { display: 'none', sign: 'always' })).toBe('+15.00')
    expect(formatMoney(0, 'EGP', { display: 'none', sign: 'always' })).toBe('0.00')
    expect(formatMoney(-1500, 'EGP', { display: 'none', sign: 'never' })).toBe('15.00')
  })

  it('keeps big amounts exact', () => {
    expect(plain(formatMoney(900719925474099312n, 'EGP'))).toBe('EGP 9,007,199,254,740,993.12')
    expect(plain(formatMoney('900719925474099312', 'EGP'))).toBe('EGP 9,007,199,254,740,993.12')
  })

  it('splits parts for table cells', () => {
    expect(moneyParts(-123456, 'egp')).toEqual({ digits: '1,234.56', sign: MINUS, currency: 'EGP', negative: true, zero: false })
    expect(moneyParts(0, 'KWD')).toEqual({ digits: '0.000', sign: '', currency: 'KWD', negative: false, zero: true })
  })
})

describe('moneySpeech (screen readers)', () => {
  it('names the currency', () => {
    expect(plain(moneySpeech(125000, 'EGP'))).toBe('1,250.00 Egyptian pounds')
    expect(plain(moneySpeech(100, 'EGP'))).toBe('1.00 Egyptian pounds')
    expect(plain(moneySpeech(1500, 'KWD'))).toBe('1.500 Kuwaiti dinars')
  })

  it('says minus for negative amounts', () => {
    expect(plain(moneySpeech(-2500, 'SAR'))).toBe('minus 25.00 Saudi riyals')
  })
})

describe('parsing typed amounts', () => {
  it('parses grouping, Arabic-Indic digits and both minus signs', () => {
    expect(parseMoneyToMinor('1,250.5', 'EGP')).toBe(125050)
    expect(parseMoneyToMinor('١٢٥٠٫٥', 'EGP')).toBe(125050)
    expect(parseMoneyToMinor('-3', 'SAR')).toBe(-300)
    expect(parseMoneyToMinor(`${MINUS}3`, 'SAR')).toBe(-300)
    expect(parseMoneyToMinor('.75', 'SAR')).toBe(75)
    expect(parseMoneyToMinor('1.234', 'KWD')).toBe(1234)
  })

  it('refuses text that is not money for the currency', () => {
    expect(parseMoneyToMinor('', 'EGP')).toBeNull()
    expect(parseMoneyToMinor('abc', 'EGP')).toBeNull()
    expect(parseMoneyToMinor('1.234', 'EGP')).toBeNull()
    expect(parseMoneyToMinor('1.2.3', 'EGP')).toBeNull()
    expect(parseMoneyToMinor('.', 'EGP')).toBeNull()
  })

  it('round-trips through the editable text', () => {
    expect(minorToInputString(125050, 'EGP')).toBe('1250.50')
    expect(parseMoneyToMinor(minorToInputString(125050, 'EGP'), 'EGP')).toBe(125050)
    expect(minorToInputString(null, 'EGP')).toBe('')
  })
})
