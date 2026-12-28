import { CircleCheck, CircleDashed, CircleDot, CircleX, Info, type LucideIcon, TriangleAlert } from 'lucide-react'
import { type MessageKey, t } from '@/i18n'
import { humanize } from '@/lib/format'

/**
 * Status tones. Monochrome by default; only three tones carry colour, and never alone: every chip shows an icon and a
 * word, so the status reads the same in greyscale, in print and to a screen reader.
 *
 * - neutral   draft, not started, closed                 (ink, dashed circle)
 * - info      informational, imported, read only          (ink, info)
 * - progress  waiting, in review, pending approval        (ink, dot)
 * - positive  done, matched, approved, recovered          (money green, check)
 * - caution   needs attention, expiring, partially paid   (ochre, triangle)
 * - negative  failed, rejected, does not foot, overdue    (brick, cross)
 */
export type StatusTone = 'neutral' | 'info' | 'progress' | 'positive' | 'caution' | 'negative'

export const STATUS_TONES: readonly StatusTone[] = ['neutral', 'info', 'progress', 'positive', 'caution', 'negative']

export const TONE_ICONS: Record<StatusTone, LucideIcon> = {
  neutral: CircleDashed,
  info: Info,
  progress: CircleDot,
  positive: CircleCheck,
  caution: TriangleAlert,
  negative: CircleX,
}

export type StatusSpec = { tone: StatusTone; label: MessageKey; icon?: LucideIcon }

/** What a chip needs: tone, words, optional icon. */
export type StatusChipContent = { tone: StatusTone; label: string; icon?: LucideIcon; state?: string }

/**
 * A feature's status vocabulary in one place:
 *
 *   const STATEMENT_STATUS = defineStatuses({
 *     PARSED: { tone: 'progress', label: 'intake.status.parsed' },
 *     FOOTED: { tone: 'positive', label: 'intake.status.footed' },
 *     DOES_NOT_FOOT: { tone: 'negative', label: 'intake.status.doesNotFoot' },
 *   })
 *   <StatusChip {...statusChipProps(STATEMENT_STATUS, row.status)} />
 */
export function defineStatuses<S extends string>(map: Record<S, StatusSpec>): Readonly<Record<S, StatusSpec>> {
  return map
}

/**
 * Props for a status code; codes the map does not know show as a neutral chip with the code in words. The code itself
 * goes to `data-state` (tests and the Playwright tours read it; the words are translated).
 */
export function statusChipProps(map: Readonly<Record<string, StatusSpec>>, status: string | null | undefined): StatusChipContent {
  const spec = status ? map[status] : undefined
  if (spec) return { tone: spec.tone, label: t(spec.label), icon: spec.icon, state: status ?? undefined }
  return { tone: 'neutral', label: status ? humanize(status) : t('kit.status.unknown'), state: status ?? undefined }
}
