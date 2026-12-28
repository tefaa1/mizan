/**
 * Money as the tours see it. The API sends integer minor units plus an ISO code (`...Minor` members next to `currency`,
 * or a platform `Money` `{"minor": 125050, "currency": "EGP"}`, SPEC 2.1); the web renders "EGP 1,250.50" with tabular
 * numerals, thousands separators and a real minus sign (U+2212) for negatives (docs/spec/design.md section 5). These
 * helpers turn rendered text back into exact minor units (no floats) and format API values the way the UI shows them,
 * for files and inputs (downloaded CSVs, amount fields) where no `data-minor` attribute exists.
 *
 * Pure functions: no Playwright import, so `tests/helpers.spec.ts` covers them without a browser. The locator-based
 * readers (`readMoney`, `expectMoney`) live in `ui.ts` and read the kit's `data-minor`/`data-currency` instead.
 */

/** U+2212 MINUS SIGN, what the web uses for negative amounts. */
export const MINUS_SIGN = '−'

/** The seed's currency, used when a rendered amount carries no code (tables with a currency column). */
export const DEFAULT_CURRENCY = 'EGP'

/** Minor units per currency (backend `Currencies.minorUnits`, web `CURRENCY_MINOR_UNITS`). */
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
  JPY: 0,
}

export function minorUnits(currency: string): number {
  const digits = CURRENCY_MINOR_UNITS[currency.trim().toUpperCase()]
  if (digits === undefined) throw new RangeError(`Unknown currency for the tours: ${currency}`)
  return digits
}

export type ParsedMoney = {
  /** Integer minor units (a safe integer). */
  minor: number
  /** The ISO code found in the text, else the fallback currency. */
  currency: string
}

/** Bidi marks and isolates that may surround numbers in mixed Arabic and English text. */
const BIDI_CONTROLS = /[‎‏؜‪-‮⁦-⁩]/g
/** Characters used as thousands separators: comma, spaces (normal, no-break, narrow no-break, thin), apostrophe. */
const GROUP_SEPARATORS = /[,    ']/g

/** Arabic-Indic and Extended Arabic-Indic digits and the Arabic separators to ASCII ("١٬٢٥٠٫٥٠" -> "1,250.50"). */
export function normalizeDigits(text: string): string {
  let out = ''
  for (const ch of text) {
    const code = ch.codePointAt(0) ?? 0
    if (code >= 0x0660 && code <= 0x0669) out += String(code - 0x0660)
    else if (code >= 0x06f0 && code <= 0x06f9) out += String(code - 0x06f0)
    else if (ch === '٫') out += '.'
    else if (ch === '٬') out += ','
    else out += ch
  }
  return out
}

/**
 * One rendered amount to exact minor units: "EGP 1,250.50", "EGP−1,250.50" (the visible text of `<Money>`, whose parts
 * are adjacent spans), "−1,250.50", "-1,250.50", "(1,250.50)", "+3.00", "1,250.50 EGP", "KWD 1,234.567",
 * "١٬٢٥٠٫٥٠". Throws when the text holds anything else (words, two amounts, more decimals than the currency has), so
 * a screen-reader sentence or a label mixed into the text fails loudly instead of being half-read.
 */
export function parseMoney(text: string, fallbackCurrency: string = DEFAULT_CURRENCY): ParsedMoney {
  const normalized = normalizeDigits(text).replace(BIDI_CONTROLS, '').trim()
  // A code is three capitals not inside a longer word; digits may touch it ("EGP1,250.50" is how adjacent spans read).
  const codes = [...new Set(normalized.match(/(?<![A-Za-z])[A-Z]{3}(?![A-Za-z])/g) ?? [])]
  if (codes.length > 1) throw new RangeError(`More than one currency in "${text}"`)
  const currency = codes[0] ?? fallbackCurrency.trim().toUpperCase()
  const digits = minorUnits(currency)

  let rest = codes.length === 1 ? normalized.replace(codes[0], ' ') : normalized
  const parenthesised = /^\s*\(.*\)\s*$/.test(rest)
  if (parenthesised) rest = rest.trim().slice(1, -1)
  const signs = rest.match(/[-+−]/g) ?? []
  if (signs.length > 1) throw new RangeError(`More than one sign in "${text}"`)
  const negative = parenthesised || signs[0] === '-' || signs[0] === MINUS_SIGN
  if (parenthesised && signs.length > 0) throw new RangeError(`Both parentheses and a sign in "${text}"`)
  rest = rest.replace(/[-+−]/, '')

  const compact = rest.replace(GROUP_SEPARATORS, '')
  const match = /^(\d+)(?:\.(\d+))?$/.exec(compact)
  if (!match) throw new RangeError(`Not a single amount: "${text}"`)
  const [, integerPart, fraction = ''] = match
  if (fraction.length > digits) throw new RangeError(`"${text}" has more decimals than ${currency} (${digits})`)
  // Grouping, when present, must be in threes: "1,25,0.00" is not an amount we render.
  const grouped = rest.trim().split('.')[0]
  if (/[,   ' ]/.test(grouped) && !/^\d{1,3}(?:[,   ' ]\d{3})*$/.test(grouped)) {
    throw new RangeError(`Unexpected digit grouping in "${text}"`)
  }

  const minor = BigInt(`${integerPart}${fraction.padEnd(digits, '0')}`) * (negative ? -1n : 1n)
  return { minor: toSafeNumber(minor, text), currency }
}

/** Parses every amount in a list of rendered texts (a table column). */
export function parseMoneyList(texts: readonly string[], fallbackCurrency: string = DEFAULT_CURRENCY): number[] {
  return texts.map((text) => parseMoney(text, fallbackCurrency).minor)
}

export type SignDisplay = 'auto' | 'always' | 'never'

/** The digits as the web shows them, without the code: "1,250.50", "−1,250.50", "+3.00" (sign "always"). */
export function formatAmount(minor: number | bigint, currency: string = DEFAULT_CURRENCY, sign: SignDisplay = 'auto'): string {
  const digits = minorUnits(currency)
  let value = toBigInt(minor)
  const negative = value < 0n
  if (negative) value = -value
  const raw = value.toString().padStart(digits + 1, '0')
  const integerPart = digits > 0 ? raw.slice(0, raw.length - digits) : raw
  const fraction = digits > 0 ? `.${raw.slice(raw.length - digits)}` : ''
  const grouped = integerPart.replace(/\B(?=(\d{3})+(?!\d))/g, ',')
  let signText = ''
  if (sign !== 'never') {
    if (negative) signText = MINUS_SIGN
    else if (sign === 'always' && value !== 0n) signText = '+'
  }
  return `${signText}${grouped}${fraction}`
}

/** "EGP 1,250.50", "EGP −1,250.50": the web's `formatMoney` (display "code"). */
export function formatMoney(minor: number | bigint, currency: string = DEFAULT_CURRENCY, sign: SignDisplay = 'auto'): string {
  return `${currency.trim().toUpperCase()} ${formatAmount(minor, currency, sign)}`
}

/** What a money input expects: plain decimal text without grouping ("1250.50", "-3.00"). */
export function formatInputAmount(minor: number | bigint, currency: string = DEFAULT_CURRENCY): string {
  const digits = minorUnits(currency)
  let value = toBigInt(minor)
  const negative = value < 0n
  if (negative) value = -value
  const raw = value.toString().padStart(digits + 1, '0')
  const integerPart = digits > 0 ? raw.slice(0, raw.length - digits) : raw
  const fraction = digits > 0 ? `.${raw.slice(raw.length - digits)}` : ''
  return `${negative ? '-' : ''}${integerPart}${fraction}`
}

/** Exact sum of minor amounts; throws if the total leaves the safe-integer range. */
export function sumMinor(values: readonly (number | bigint)[]): number {
  let total = 0n
  for (const value of values) total += toBigInt(value)
  return toSafeNumber(total, 'sum')
}

function toBigInt(value: number | bigint): bigint {
  if (typeof value === 'bigint') return value
  if (!Number.isSafeInteger(value)) throw new RangeError(`Not an integer amount of minor units: ${value}`)
  return BigInt(value)
}

function toSafeNumber(value: bigint, source: string): number {
  const number = Number(value)
  if (!Number.isSafeInteger(number)) throw new RangeError(`Amount outside the safe-integer range: ${source}`)
  return number
}
