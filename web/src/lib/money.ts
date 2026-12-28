/**
 * Money for display. The API sends integer minor units plus an ISO 4217 code (`{"amountMinor": 125050, "currency":
 * "EGP"}`, SPEC 2.1); nothing here ever goes through a float. Amounts are turned into exact decimal strings with BigInt
 * and handed to Intl as strings, so 9007199254740993.12 prints as itself.
 *
 * - Minor units per currency follow the backend's `Currencies.minorUnits`: EGP, SAR, USD 2; KWD, BHD, OMR 3.
 *   Other codes fall back to Intl's ISO data (JPY 0), then to 2.
 * - Negative amounts carry a real minus sign (U+2212), never colour alone.
 * - {@link moneySpeech} is the screen-reader text: "minus 1,250.00 Egyptian pounds".
 */

export type MinorAmount = number | bigint | string

export const MONEY_LOCALE = 'en-GB'

/** U+2212 MINUS SIGN: same width as a plus sign, reads as "minus" in screen readers. */
export const MINUS = '−'

/** Minor units of the currencies Mizan supports (backend `Currencies.minorUnits`). */
export const CURRENCY_MINOR_UNITS: Readonly<Record<string, number>> = {
  EGP: 2,
  SAR: 2,
  USD: 2,
  EUR: 2,
  GBP: 2,
  AED: 2,
  KWD: 3,
  BHD: 3,
  OMR: 3,
  JOD: 3,
}

const intlCache = new Map<string, Intl.NumberFormat>()

function numberFormat(key: string, create: () => Intl.NumberFormat): Intl.NumberFormat {
  let formatter = intlCache.get(key)
  if (!formatter) {
    formatter = create()
    intlCache.set(key, formatter)
  }
  return formatter
}

/** Number of minor-unit digits of a currency: EGP 2, KWD 3, JPY 0; unknown codes 2. */
export function currencyDigits(currency: string): number {
  const code = currency.trim().toUpperCase()
  const known = CURRENCY_MINOR_UNITS[code]
  if (known !== undefined) return known
  try {
    const formatter = numberFormat(`digits:${code}`, () => new Intl.NumberFormat(MONEY_LOCALE, { style: 'currency', currency: code }))
    return formatter.resolvedOptions().maximumFractionDigits ?? 2
  } catch {
    return 2
  }
}

/** Integer minor units as a BigInt; throws RangeError for anything that is not an integer. */
export function toMinorBigInt(minor: MinorAmount): bigint {
  if (typeof minor === 'bigint') return minor
  if (typeof minor === 'number') {
    if (!Number.isFinite(minor) || !Number.isInteger(minor)) throw new RangeError(`Not an integer amount of minor units: ${minor}`)
    return BigInt(minor)
  }
  const trimmed = minor.trim()
  if (!/^-?\d+$/.test(trimmed)) throw new RangeError(`Not an integer amount of minor units: ${minor}`)
  return BigInt(trimmed)
}

/** Exact decimal string: (123456, 2) -> "1234.56", (-5, 3) -> "-0.005", (7, 0) -> "7". */
export function minorToDecimalString(minor: MinorAmount, digits: number): string {
  let value = toMinorBigInt(minor)
  const negative = value < 0n
  if (negative) value = -value
  const raw = value.toString().padStart(digits + 1, '0')
  const integerPart = digits > 0 ? raw.slice(0, raw.length - digits) : raw
  const fraction = digits > 0 ? raw.slice(raw.length - digits) : ''
  return `${negative ? '-' : ''}${integerPart}${fraction ? `.${fraction}` : ''}`
}

export type MoneySign = 'auto' | 'always' | 'never'

export type MoneyParts = {
  /** "1,250.00" (no sign) */
  digits: string
  /** "", MINUS or "+" */
  sign: string
  /** "EGP" */
  currency: string
  negative: boolean
  zero: boolean
}

/** Grouped absolute amount, its sign and the currency code, for cells that style each part. */
export function moneyParts(minor: MinorAmount, currency: string, sign: MoneySign = 'auto'): MoneyParts {
  const code = currency.trim().toUpperCase()
  const digits = currencyDigits(code)
  const value = toMinorBigInt(minor)
  const negative = value < 0n
  const zero = value === 0n
  const absolute = minorToDecimalString(negative ? -value : value, digits) as `${number}`
  const grouped = numberFormat(`plain:${digits}`, () =>
    new Intl.NumberFormat(MONEY_LOCALE, { minimumFractionDigits: digits, maximumFractionDigits: digits, useGrouping: true }),
  ).format(absolute)
  let signText = ''
  if (sign !== 'never') {
    if (negative) signText = MINUS
    else if (sign === 'always' && !zero) signText = '+'
  }
  return { digits: grouped, sign: signText, currency: code, negative, zero }
}

export type FormatMoneyOptions = {
  /** "code" (default): "EGP 1,250.00"; "none": "1,250.00". */
  display?: 'code' | 'none'
  sign?: MoneySign
}

/** "EGP 1,250.00", "EGP −1,250.00", "KWD 1,234.567"; exact, with the currency's own decimals. */
export function formatMoney(minor: MinorAmount, currency: string, options: FormatMoneyOptions = {}): string {
  const parts = moneyParts(minor, currency, options.sign ?? 'auto')
  const amount = `${parts.sign}${parts.digits}`
  return options.display === 'none' ? amount : `${parts.currency} ${amount}`
}

/**
 * Screen-reader text: "1,250.00 Egyptian pounds", "minus 0.500 Kuwaiti dinars". The UI passes its translated word
 * for minus (`t('kit.money.minus')`); the default keeps this module usable without the catalog.
 */
export function moneySpeech(minor: MinorAmount, currency: string, minusWord = 'minus'): string {
  const code = currency.trim().toUpperCase()
  const digits = currencyDigits(code)
  const value = toMinorBigInt(minor)
  const negative = value < 0n
  const absolute = minorToDecimalString(negative ? -value : value, digits) as `${number}`
  let spoken: string
  try {
    spoken = numberFormat(`speech:${code}`, () =>
      new Intl.NumberFormat(MONEY_LOCALE, {
        style: 'currency',
        currency: code,
        currencyDisplay: 'name',
        minimumFractionDigits: digits,
        maximumFractionDigits: digits,
      }),
    ).format(absolute)
  } catch {
    spoken = `${moneyParts(value < 0n ? -value : value, code).digits} ${code}`
  }
  return negative ? `${minusWord} ${spoken}` : spoken
}

/** Arabic-Indic (٠-٩) and Extended Arabic-Indic (۰-۹) digits and separators to ASCII. */
export function normalizeDigits(input: string): string {
  let out = ''
  for (const ch of input) {
    const code = ch.codePointAt(0) ?? 0
    if (code >= 0x0660 && code <= 0x0669) out += String(code - 0x0660)
    else if (code >= 0x06f0 && code <= 0x06f9) out += String(code - 0x06f0)
    else if (ch === '٫') out += '.' // Arabic decimal separator
    else if (ch === '٬') out += ',' // Arabic thousands separator
    else out += ch
  }
  return out
}

/**
 * What a person typed ("1,250.5", "١٢٥٠٫٥", "-3", "−3") to integer minor units; null when it is not an amount of
 * that currency (more decimals than the currency has, or not a number).
 */
export function parseMoneyToMinor(input: string, currency: string): number | null {
  const cleaned = normalizeDigits(input)
    .replace(/−/g, '-')
    .replace(/[\s,  ]/g, '')
  if (!cleaned) return null
  const match = /^(-)?(\d*)(?:\.(\d*))?$/.exec(cleaned)
  if (!match) return null
  const [, negative, integerDigits = '', fractionDigits = ''] = match
  if (!integerDigits && !fractionDigits) return null
  const digits = currencyDigits(currency)
  if (fractionDigits.length > digits) return null
  const minor = BigInt(`${integerDigits || '0'}${fractionDigits.padEnd(digits, '0')}`) * (negative ? -1n : 1n)
  const asNumber = Number(minor)
  return Number.isSafeInteger(asNumber) ? asNumber : null
}

/** Minor units back to the plain editable text a money input shows ("1250.50"). */
export function minorToInputString(minor: MinorAmount | null | undefined, currency: string): string {
  if (minor === null || minor === undefined || minor === '') return ''
  try {
    return minorToDecimalString(minor, currencyDigits(currency))
  } catch {
    return ''
  }
}

/** Sum of minor amounts, exact (BigInt). */
export function sumMinor(values: readonly MinorAmount[]): bigint {
  let total = 0n
  for (const value of values) total += toMinorBigInt(value)
  return total
}
