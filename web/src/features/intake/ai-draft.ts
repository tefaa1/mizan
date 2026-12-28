import type { AiDraft } from '@/features/intake/api'
import { t, tOr } from '@/i18n'

/** Words for a reason key of a draft (validators, model outcomes, switches); the key itself when there are none. */
export function draftReason(reason: string | null | undefined, params: Record<string, unknown> = {}): string {
  const key = `intake.ai.reason.${reason ?? 'model_error'}`
  const text = tOr(key, reason ?? '')
  const rule = typeof params.rule === 'string' ? params.rule : null
  const at = typeof params.cell === 'string' ? params.cell : null
  return [text, at && t('intake.ai.at', { cell: at }), rule && t('intake.ai.rule', { rule })].filter(Boolean).join(' ')
}

export function isDrafting(draft: AiDraft | null | undefined): boolean {
  return draft?.state === 'QUEUED' || draft?.state === 'RUNNING'
}
