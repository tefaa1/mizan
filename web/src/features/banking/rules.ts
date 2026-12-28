import { formatMoney, t } from '@/i18n'
import type { BankRuleDto } from './api'

/** The conditions of a bank rule in words (docs/spec/banking.md 9): every set condition must hold. */
export function ruleConditions(rule: Pick<BankRuleDto, 'direction' | 'narrationAny' | 'referencePrefix' | 'transferReferencePrefix' | 'amountMinMinor' | 'amountMaxMinor'>, currency = 'EGP'): string[] {
  const out: string[] = []
  if (rule.direction && rule.direction !== 'ANY') out.push(t(`banking.rules.direction.${rule.direction}`))
  if (rule.narrationAny && rule.narrationAny.length > 0) out.push(t('banking.rules.cond.narration', { tokens: rule.narrationAny.map((token) => `“${token}”`).join(', ') }))
  if (rule.referencePrefix) out.push(t('banking.rules.cond.reference', { prefix: rule.referencePrefix }))
  if (rule.transferReferencePrefix) out.push(t('banking.rules.cond.transfer', { prefix: rule.transferReferencePrefix }))
  if (rule.amountMinMinor !== undefined && rule.amountMinMinor !== null) out.push(t('banking.rules.cond.min', { amount: formatMinor(rule.amountMinMinor, currency) }))
  if (rule.amountMaxMinor !== undefined && rule.amountMaxMinor !== null) out.push(t('banking.rules.cond.max', { amount: formatMinor(rule.amountMaxMinor, currency) }))
  return out
}

function formatMinor(minor: number, currency: string): string {
  return formatMoney(minor, currency)
}

