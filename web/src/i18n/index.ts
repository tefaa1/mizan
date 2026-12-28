import { catalog, type MessageKey } from '@/i18n/catalog'
import { formatMessage, type MessageVars } from '@/i18n/translate'
import { getDisplayTimeZone, setDisplayTimeZone } from '@/lib/format'

/**
 * i18n for Mizan's web app. English first (PRODUCT 8.6): every UI string goes through `t(key, vars)` over the English
 * catalogs that each feature declares in its `messages.ts`; Arabic is data (names, narrations, file headers), rendered
 * with dir="auto" and IBM Plex Sans Arabic, never translated UI. An Arabic UI later means one more catalog, not a hunt
 * for strings.
 *
 *   t('ledger.accounts.title')                                -> "Chart of accounts"
 *   t('shell.clock.submit', { count: 3 })                     -> "Advance 3 business days"
 *   t('shell.noAccess.detail', { name, title, permission })   -> "... does not hold banking:read ..."
 */
export type { MessageKey }
export type { MessageValue, MessageVars } from '@/i18n/translate'
export { defineMessages } from '@/i18n/define'

export const LOCALE = 'en'

const messages: Readonly<Record<string, string>> = catalog

export function hasMessage(key: string): key is MessageKey {
  return Object.hasOwn(messages, key)
}

/** The English text of a message, formatted with `vars`. An unknown key comes back as itself (and warns in dev). */
export function t(key: MessageKey, vars?: MessageVars): string {
  const template = messages[key]
  if (template === undefined) {
    if (import.meta.env?.DEV) console.warn(`[i18n] missing message "${key}"`)
    return key
  }
  return template.includes('{') ? formatMessage(template, vars, LOCALE) : template
}

/** For keys built at run time (`intake.status.${code}`): the message when it exists, else the fallback (formatted too). */
export function tOr(key: string, fallback: string, vars?: MessageVars): string {
  if (hasMessage(key)) return t(key, vars)
  return fallback.includes('{') ? formatMessage(fallback, vars, LOCALE) : fallback
}

// Formatting helpers, one import away from t(): exact money from minor units, business dates, instants in the
// entity's time zone, counts with tabular figures.
export {
  formatBasisPoints,
  formatDate,
  formatDateTime,
  formatDuration,
  formatLocalDate,
  formatNumber,
  formatPercent,
  formatRelative,
  formatTime,
  getDisplayTimeZone as entityTimeZone,
  type LocalDateStyle,
} from '@/lib/format'
export { currencyDigits, formatMoney, type MinorAmount, moneyParts, moneySpeech } from '@/lib/money'

/** The shell calls this with the entity's zone from the demo clock; instants then render in that zone. */
export function setEntityTimeZone(timeZone: string | null | undefined): void {
  setDisplayTimeZone(timeZone)
}

/** "1 business day", "3 business days". */
export function formatBusinessDays(count: number): string {
  return t('common.businessDays', { count })
}

/** Deadline wording from a signed business-day count: "Due in 3 business days", "Due today", "Overdue by 2 business days". */
export function formatDueIn(businessDays: number): string {
  if (businessDays === 0) return t('common.dueToday')
  return businessDays > 0 ? t('common.dueIn', { count: businessDays }) : t('common.overdueBy', { count: -businessDays })
}

export { getDisplayTimeZone }
