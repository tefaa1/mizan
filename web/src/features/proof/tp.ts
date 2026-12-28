import { messages } from '@/features/proof/messages'
import { type MessageVars, tOr } from '@/i18n'

export type ProofMessageKey = keyof typeof messages

/**
 * t() for the proof folder, working before and after the folder is registered in src/i18n/catalog.ts: the catalog's
 * text when the key is there, else this folder's (the same text). Kept apart from messages.ts so the catalog can import
 * messages.ts without an import cycle.
 */
export function tp(key: ProofMessageKey, vars?: MessageVars): string {
  return tOr(key, messages[key], vars)
}
