import { StatusChip, type StatusChipProps } from '@/components/kit/StatusChip'
import { stateTone } from '@/components/kit/state-tone'
import { humanize } from '@/lib/format'

type StateChipProps = Omit<StatusChipProps, 'tone' | 'label' | 'state'> & {
  /** The API's state code ("PENDING_APPROVAL"); shown in words, kept as data-state. */
  state: string | null | undefined
  /** Extra words after the state ("on hold"). */
  note?: string
  tone?: StatusChipProps['tone']
}

/** A document's state for screens without their own vocabulary: the code in words, with the tone it usually means. */
export function StateChip({ state, note, tone, ...props }: StateChipProps) {
  const words = state ? humanize(state) : '—'
  return <StatusChip state={state ?? undefined} tone={tone ?? stateTone(state)} label={note ? `${words} · ${note}` : words} {...props} />
}
