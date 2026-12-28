/**
 * Formats one message with variables. A deliberately small subset of ICU MessageFormat, enough for an English-first
 * UI whose catalogs a translator can later copy for Arabic:
 *
 *   {name}                                   variable (number and bigint values are grouped: 1,250)
 *   {count, plural, =0 {…} one {…} other {…}} plural by Intl.PluralRules; `#` is the formatted count
 *   {kind, select, bank {…} card {…} other {…}} select by string value
 *
 * Literal braces are not supported (no message needs them). A variable that is missing stays visible as `{name}`, so a
 * forgotten argument shows up on screen and in tests instead of silently vanishing.
 */

export type MessageValue = string | number | bigint | null | undefined
export type MessageVars = Readonly<Record<string, MessageValue>>

const numberFormatters = new Map<string, Intl.NumberFormat>()
const pluralRules = new Map<string, Intl.PluralRules>()

function formatValue(value: number | bigint, locale: string): string {
  let formatter = numberFormatters.get(locale)
  if (!formatter) {
    formatter = new Intl.NumberFormat(locale === 'en' ? 'en-GB' : locale, { maximumFractionDigits: 3 })
    numberFormatters.set(locale, formatter)
  }
  return formatter.format(value)
}

function pluralCategory(value: number, locale: string): Intl.LDMLPluralRule {
  let rules = pluralRules.get(locale)
  if (!rules) {
    rules = new Intl.PluralRules(locale)
    pluralRules.set(locale, rules)
  }
  return rules.select(value)
}

/** Index of the `}` that closes the `{` at `open`, or -1. */
function closingBrace(text: string, open: number): number {
  let depth = 0
  for (let i = open; i < text.length; i += 1) {
    if (text[i] === '{') depth += 1
    else if (text[i] === '}') {
      depth -= 1
      if (depth === 0) return i
    }
  }
  return -1
}

/** "=0 {none} one {# day} other {# days}" -> Map { "=0" => "none", "one" => "# day", "other" => "# days" } */
function parseOptions(text: string): Map<string, string> {
  const options = new Map<string, string>()
  let i = 0
  while (i < text.length) {
    while (i < text.length && /\s/.test(text[i])) i += 1
    const start = i
    while (i < text.length && text[i] !== '{' && !/\s/.test(text[i])) i += 1
    const selector = text.slice(start, i)
    while (i < text.length && /\s/.test(text[i])) i += 1
    if (!selector || text[i] !== '{') break
    const end = closingBrace(text, i)
    if (end === -1) break
    options.set(selector, text.slice(i + 1, end))
    i = end + 1
  }
  return options
}

function formatArgument(body: string, vars: MessageVars, locale: string, pluralValue: string | undefined): string {
  const firstComma = body.indexOf(',')
  if (firstComma === -1) {
    const name = body.trim()
    if (!(name in vars)) return `{${name}}`
    const value = vars[name]
    if (value === null || value === undefined) return ''
    return typeof value === 'string' ? value : formatValue(value, locale)
  }
  const name = body.slice(0, firstComma).trim()
  const rest = body.slice(firstComma + 1)
  const secondComma = rest.indexOf(',')
  const type = (secondComma === -1 ? rest : rest.slice(0, secondComma)).trim()
  const optionsText = secondComma === -1 ? '' : rest.slice(secondComma + 1)
  const value = vars[name]

  if (type === 'number') {
    if (typeof value === 'number' || typeof value === 'bigint') return formatValue(value, locale)
    return value === null || value === undefined ? '' : String(value)
  }
  if (type === 'plural') {
    const options = parseOptions(optionsText)
    const count = typeof value === 'bigint' ? Number(value) : typeof value === 'number' ? value : Number(value)
    if (!Number.isFinite(count)) return `{${name}}`
    const chosen = options.get(`=${count}`) ?? options.get(pluralCategory(count, locale)) ?? options.get('other') ?? ''
    const shown = typeof value === 'bigint' ? formatValue(value, locale) : formatValue(count, locale)
    return formatMessage(chosen, vars, locale, shown)
  }
  if (type === 'select') {
    const options = parseOptions(optionsText)
    const chosen = options.get(String(value)) ?? options.get('other') ?? ''
    return formatMessage(chosen, vars, locale, pluralValue)
  }
  return `{${body}}`
}

/** Formats `template` with `vars`. `pluralValue` replaces `#` inside a plural branch. */
export function formatMessage(template: string, vars: MessageVars = {}, locale = 'en', pluralValue?: string): string {
  let out = ''
  let i = 0
  while (i < template.length) {
    const ch = template[i]
    if (ch === '{') {
      const end = closingBrace(template, i)
      if (end === -1) {
        out += template.slice(i)
        break
      }
      out += formatArgument(template.slice(i + 1, end), vars, locale, pluralValue)
      i = end + 1
      continue
    }
    if (ch === '#' && pluralValue !== undefined) {
      out += pluralValue
      i += 1
      continue
    }
    out += ch
    i += 1
  }
  return out
}
