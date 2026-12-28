import { CodeId } from '@/components/kit/CodeId'
import { StatusChip } from '@/components/kit/StatusChip'
import { BADGE_ICONS } from '@/features/ledger/statuses'
import { t } from '@/i18n'

/** The journal number, or a chip saying the numbering job has not reached it yet (ADR-011). */
export function JournalNumber({ number, id }: { number?: string | null; id?: string }) {
  if (number) return <CodeId value={number} data-testid={id ? `journals-number-${id}` : undefined} />
  return <StatusChip tone="progress" label={t('ledger.journals.unnumbered')} title={t('ledger.journals.unnumberedHint')} state="UNNUMBERED" />
}

/** A journal posted after its document date's period closed (it went into the next open period). */
export function LateChip() {
  return <StatusChip tone="caution" icon={BADGE_ICONS.late} label={t('ledger.journals.late')} title={t('ledger.journals.lateHint')} state="LATE" />
}
