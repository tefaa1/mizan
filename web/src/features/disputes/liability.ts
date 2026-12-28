import type { components } from '@/api/schema'

type ContractTerms = components['schemas']['ContractTerms']
export type LiabilityRule = components['schemas']['LiabilityRule']

/** The contract's liability rule for an exception type: the type's own rule, else the DEFAULT one. */
export function liabilityRuleFor(terms: ContractTerms | undefined, type: string | undefined): LiabilityRule | undefined {
  if (!terms?.liability) return undefined
  return (type ? terms.liability[type] : undefined) ?? terms.liability.DEFAULT
}

/** The claim window of an exception type in business days (contract `claimWindowsBd`), when the contract names one. */
export function claimWindowFor(terms: ContractTerms | undefined, type: string | undefined): number | undefined {
  if (!terms?.claimWindowsBd || !type) return undefined
  const days = terms.claimWindowsBd[type]
  return typeof days === 'number' ? days : undefined
}
