/**
 * A feature's message catalog: `defineMessages('ledger', { 'accounts.title': 'Chart of accounts' })` gives
 * `{ 'ledger.accounts.title': 'Chart of accounts' }` with the prefixed keys in its type, so `t('ledger.accounts.title')`
 * is checked by the compiler. Every feature folder has a `messages.ts` built with this; `@/i18n/catalog` merges them.
 *
 * Message syntax (a small ICU subset, see `./translate.ts`):
 * - `{name}` inserts a variable (numbers are grouped: 1,250);
 * - `{count, plural, =0 {none} one {# day} other {# days}}` picks by count, `#` is the formatted count;
 * - `{kind, select, bank {Bank} other {Other}}` picks by value.
 */
export type Messages<NS extends string, T extends Record<string, string>> = {
  readonly [K in keyof T & string as `${NS}.${K}`]: string
}

export function defineMessages<const NS extends string, const T extends Record<string, string>>(namespace: NS, messages: T): Messages<NS, T> {
  const out: Record<string, string> = {}
  for (const [key, value] of Object.entries(messages)) out[`${namespace}.${key}`] = value
  return out as Messages<NS, T>
}
