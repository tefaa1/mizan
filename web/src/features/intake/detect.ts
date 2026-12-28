/**
 * How the values of a layout are written, guessed from its cells the way the baseline does (intake.md 7, step 4), so
 * the mapper starts from the right number and date settings. Pure functions over the raw texts the grid sends.
 */

export type DigitSet = 'AUTO' | 'LATIN' | 'ARABIC_INDIC'
export type DecimalSeparator = 'DOT' | 'COMMA' | 'ARABIC'
export type ThousandsSeparator = 'NONE' | 'COMMA' | 'DOT' | 'SPACE' | 'ARABIC'
export type SignConvention = 'SIGNED' | 'PARENTHESES' | 'TRAILING_MINUS' | 'DEBIT_CREDIT'
export type DateOrder = 'YMD' | 'DMY' | 'MDY' | 'EXCEL_SERIAL_1900' | 'EXCEL_SERIAL_1904'

export type NumberFormat = {
  digits: DigitSet
  decimalSeparator: DecimalSeparator
  thousandsSeparator: ThousandsSeparator
  sign: SignConvention
}

/** The DSL defaults (6.1): digits AUTO, decimal DOT, thousands COMMA, SIGNED. */
export const DEFAULT_NUMBER_FORMAT: NumberFormat = { digits: 'AUTO', decimalSeparator: 'DOT', thousandsSeparator: 'COMMA', sign: 'SIGNED' }

const ARABIC_INDIC = /[٠-٩۰-۹]/
const LATIN_DIGIT = /[0-9]/
const ARABIC_DECIMAL = '٫'
const ARABIC_THOUSANDS = '٬'

/** Arabic-Indic (and Extended Arabic-Indic) digits as ASCII digits. */
export function toLatinDigits(text: string): string {
  return text
    .replace(/[٠-٩]/g, (digit) => String(digit.charCodeAt(0) - 0x0660))
    .replace(/[۰-۹]/g, (digit) => String(digit.charCodeAt(0) - 0x06f0))
}

function stripMarks(text: string): string {
  return text.replace(/[‎‏‪-‮⁦-⁩؜]/g, '').trim()
}

/**
 * Number settings from amount texts: the digit set when only one appears (else AUTO), the separators the texts use,
 * and the sign convention: DEBIT_CREDIT when debit and credit columns are bound, PARENTHESES when "(...)" appears,
 * TRAILING_MINUS when "...-" appears, else SIGNED. Without any text amounts (native number cells) it gives the
 * DSL defaults, with DEBIT_CREDIT when asked.
 */
export function detectNumberFormat(texts: readonly string[], options: { debitCredit?: boolean } = {}): NumberFormat {
  const samples = texts.map(stripMarks).filter((text) => text !== '' && (LATIN_DIGIT.test(text) || ARABIC_INDIC.test(text)))
  const sign: SignConvention = options.debitCredit
    ? 'DEBIT_CREDIT'
    : samples.some((text) => /^\(.*\)$/.test(text))
      ? 'PARENTHESES'
      : samples.some((text) => /[0-9٠-٩۰-۹]\s*-$/.test(text))
        ? 'TRAILING_MINUS'
        : 'SIGNED'
  if (samples.length === 0) return { ...DEFAULT_NUMBER_FORMAT, sign }

  const hasArabic = samples.some((text) => ARABIC_INDIC.test(text))
  const hasLatin = samples.some((text) => LATIN_DIGIT.test(text))
  const digits: DigitSet = hasArabic && !hasLatin ? 'ARABIC_INDIC' : hasLatin && !hasArabic ? 'LATIN' : 'AUTO'

  const latin = samples.map((text) => toLatinDigits(text).replace(/[()\s+-]/g, ''))
  let decimal: DecimalSeparator
  if (samples.some((text) => text.includes(ARABIC_DECIMAL))) {
    decimal = 'ARABIC'
  } else if (latin.some((text) => text.includes('.') && text.includes(','))) {
    // Both appear: the one that comes last is the decimal separator.
    const mixed = latin.find((text) => text.includes('.') && text.includes(',')) ?? ''
    decimal = mixed.lastIndexOf(',') > mixed.lastIndexOf('.') ? 'COMMA' : 'DOT'
  } else if (latin.some((text) => /,\d{1,2}$/.test(text)) && !latin.some((text) => /\.\d{1,2}$/.test(text))) {
    decimal = 'COMMA'
  } else if (latin.some((text) => /^\d{1,3}(\.\d{3}){2,}$/.test(text))) {
    decimal = 'COMMA'
  } else {
    decimal = 'DOT'
  }

  let thousands: ThousandsSeparator = 'NONE'
  if (samples.some((text) => text.includes(ARABIC_THOUSANDS))) thousands = 'ARABIC'
  else if (decimal !== 'COMMA' && latin.some((text) => /\d,\d{3}(\D|$)/.test(text))) thousands = 'COMMA'
  else if (decimal === 'COMMA' && latin.some((text) => /\d\.\d{3}(\D|$)/.test(text))) thousands = 'DOT'
  else if (samples.some((text) => /\d[   ]\d{3}/.test(toLatinDigits(text)))) thousands = 'SPACE'
  return { digits, decimalSeparator: decimal, thousandsSeparator: thousands, sign }
}

type DateParts = { year: number; month: number; day: number }

function validDate({ year, month, day }: DateParts): boolean {
  if (month < 1 || month > 12 || day < 1 || year < 1900 || year > 2200) return false
  const days = new Date(Date.UTC(year, month, 0)).getUTCDate()
  return day <= days
}

function fullYear(text: string): number {
  const value = Number(text)
  return text.length <= 2 ? 2000 + value : value
}

function readDate(text: string, order: 'YMD' | 'DMY' | 'MDY'): boolean {
  const datePart = toLatinDigits(stripMarks(text)).split(/[T\s]/)[0]
  const parts = datePart.split(/[/.-]/)
  if (parts.length !== 3 || parts.some((part) => !/^\d{1,4}$/.test(part))) return false
  const [a, b, c] = parts
  if (order === 'YMD') return a.length === 4 && validDate({ year: Number(a), month: Number(b), day: Number(c) })
  if (c.length !== 4 && c.length !== 2) return false
  if (order === 'DMY') return validDate({ year: fullYear(c), month: Number(b), day: Number(a) })
  return validDate({ year: fullYear(c), month: Number(a), day: Number(b) })
}

/**
 * The date order of text dates: YMD, then DMY, then MDY, the first that reads every date; a DMY/MDY tie goes to DMY
 * (Egyptian files). Five-digit numbers are Excel serials. Null when there are no text dates (native date cells need no
 * format) or none of the orders reads them all.
 */
export function detectDateOrder(texts: readonly string[]): DateOrder | null {
  const samples = texts.map(stripMarks).filter((text) => text !== '')
  if (samples.length === 0) return null
  if (samples.every((text) => /^\d{5}(\.\d+)?$/.test(toLatinDigits(text)))) return 'EXCEL_SERIAL_1900'
  for (const order of ['YMD', 'DMY', 'MDY'] as const) {
    if (samples.every((text) => readDate(text, order))) return order
  }
  return null
}

/** Example rendering of a date order for labels and hints. */
export const DATE_PATTERNS: Record<DateOrder, string> = {
  YMD: 'yyyy-MM-dd',
  DMY: 'dd/MM/yyyy',
  MDY: 'MM/dd/yyyy',
  EXCEL_SERIAL_1900: 'Excel serial (1900)',
  EXCEL_SERIAL_1904: 'Excel serial (1904)',
}

const DECIMAL_CHAR: Record<DecimalSeparator, string> = { DOT: '.', COMMA: ',', ARABIC: ARABIC_DECIMAL }
const THOUSANDS_CHAR: Record<ThousandsSeparator, string> = { NONE: '', COMMA: ',', DOT: '.', SPACE: ' ', ARABIC: ARABIC_THOUSANDS }

/**
 * Reads an amount text with the given settings into minor units (2 decimals), or null when the text does not follow
 * them. The mapper uses it to show, next to each sample, what the parser will make of it.
 */
export function readAmount(text: string, format: NumberFormat, scale = 2): bigint | null {
  let value = stripMarks(text)
  if (value === '') return null
  if (format.digits === 'LATIN' && ARABIC_INDIC.test(value)) return null
  if (format.digits === 'ARABIC_INDIC' && LATIN_DIGIT.test(value)) return null
  value = toLatinDigits(value)
  let negative = false
  if (value.startsWith('-')) {
    negative = true
    value = value.slice(1).trim()
  } else if (format.sign === 'PARENTHESES' && /^\(.*\)$/.test(value)) {
    negative = true
    value = value.slice(1, -1).trim()
  } else if (format.sign === 'TRAILING_MINUS' && value.endsWith('-')) {
    negative = true
    value = value.slice(0, -1).trim()
  }
  const thousands = THOUSANDS_CHAR[format.thousandsSeparator]
  if (thousands) value = value.split(thousands).join('')
  const decimal = DECIMAL_CHAR[format.decimalSeparator]
  const [whole, fraction = '', extra] = value.split(decimal)
  if (extra !== undefined || !/^\d+$/.test(whole) || !/^\d*$/.test(fraction) || fraction.length > scale) return null
  const minor = BigInt(whole) * 10n ** BigInt(scale) + BigInt((fraction || '0').padEnd(scale, '0'))
  return negative ? -minor : minor
}
