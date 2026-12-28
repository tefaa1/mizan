import { messages as ai } from '@/features/ai/messages'
import { messages as approvals } from '@/features/approvals/messages'
import { messages as audit } from '@/features/audit/messages'
import { messages as auth } from '@/features/auth/messages'
import { messages as banking } from '@/features/banking/messages'
import { messages as cockpit } from '@/features/cockpit/messages'
import { messages as commerce } from '@/features/commerce/messages'
import { messages as demo } from '@/features/demo/messages'
import { messages as disputes } from '@/features/disputes/messages'
import { messages as exports } from '@/features/exports/messages'
import { messages as golive } from '@/features/golive/messages'
import { messages as intake } from '@/features/intake/messages'
import { messages as integrations } from '@/features/integrations/messages'
import { messages as jobs } from '@/features/jobs/messages'
import { messages as landing } from '@/features/landing/messages'
import { messages as ledger } from '@/features/ledger/messages'
import { messages as postingrules } from '@/features/postingrules/messages'
import { messages as proof } from '@/features/proof/messages'
import { messages as providers } from '@/features/providers/messages'
import { messages as reports } from '@/features/reports/messages'
import { messages as settings } from '@/features/settings/messages'
import { messages as users } from '@/features/users/messages'
import { messages as payables } from '@/features/payables/messages'
import { messages as portal } from '@/features/portal/messages'
import { messages as refunds } from '@/features/refunds/messages'
import { messages as scorecards } from '@/features/scorecards/messages'
import { messages as tax } from '@/features/tax/messages'
import { messages as close } from '@/features/close/messages'
import { messages as statements } from '@/features/statements/messages'
import { messages as treasury } from '@/features/treasury/messages'
import { messages as profitability } from '@/features/profitability/messages'
import { messages as shell } from '@/i18n/messages'

/**
 * Every English message of the app: the shell's and each feature's `messages.ts`. Keys are namespaced by feature
 * (`ledger.accounts.title`), so two catalogs can never define the same key; a test checks it anyway.
 * A new feature folder adds one import here and one entry in `catalogParts`.
 */
export const catalogParts = {
  shell,
  landing,
  auth,
  demo,
  cockpit,
  approvals,
  golive,
  commerce,
  intake,
  providers,
  banking,
  disputes,
  ledger,
  postingrules,
  reports,
  exports,
  proof,
  settings,
  users,
  audit,
  integrations,
  jobs,
  payables,
  portal,
  refunds,
  scorecards,
  tax,
  close,
  statements,
  treasury,
  profitability,
  ai,
} as const

export const catalog = {
  ...shell,
  ...landing,
  ...auth,
  ...demo,
  ...cockpit,
  ...approvals,
  ...golive,
  ...commerce,
  ...intake,
  ...providers,
  ...banking,
  ...disputes,
  ...ledger,
  ...postingrules,
  ...reports,
  ...exports,
  ...proof,
  ...settings,
  ...users,
  ...audit,
  ...integrations,
  ...jobs,
  ...payables,
  ...portal,
  ...refunds,
  ...scorecards,
  ...tax,
  ...close,
  ...statements,
  ...treasury,
  ...profitability,
  ...ai,
}

export type MessageKey = keyof typeof catalog
