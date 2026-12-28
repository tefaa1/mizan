import { useQueryClient } from '@tanstack/react-query'
import { useMemo } from 'react'
import { SHELL_TOPICS, shellEventHandlers } from '@/app/live'
import { resyncSession } from '@/app/session-sync'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import { useNow } from '@/hooks/use-now'
import { type StreamStatus, useEventStream } from '@/hooks/useEventStream'
import { t } from '@/i18n'
import { formatRelative } from '@/lib/format'
import { cn } from '@/lib/utils'

const LABEL = {
  open: 'shell.live.open',
  connecting: 'shell.live.connecting',
  reconnecting: 'shell.live.reconnecting',
  idle: 'shell.live.idle',
} as const satisfies Record<StreamStatus, string>

/**
 * Keeps the shell's single event stream open and shows its state. The marker differs in shape, not only colour:
 * a solid dot while live, a hollow ring while (re)connecting, a struck ring when off. Screens stay correct without it
 * (they refetch on navigation), just less fresh.
 */
export function LiveStatus() {
  const queryClient = useQueryClient()
  const handlers = useMemo(() => shellEventHandlers(queryClient), [queryClient])
  const { status, lastEventAt } = useEventStream(SHELL_TOPICS, handlers, {
    // A stream that keeps failing may mean the session ended or changed in another tab: the session sync asks
    // /me and follows (to the login page, or to the new persona).
    onError: (failures) => {
      if (failures === 2) void resyncSession()
    },
  })
  const now = useNow()
  const tip =
    status === 'open'
      ? lastEventAt
        ? t('shell.live.tipLast', { when: formatRelative(lastEventAt, now) })
        : t('shell.live.tipOpen')
      : status === 'idle'
        ? t('shell.live.tipIdle')
        : t('shell.live.tipReconnecting')

  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <span
          tabIndex={0}
          role="status"
          data-testid="live-status"
          data-status={status}
          className="inline-flex h-7 shrink-0 items-center gap-1.5 rounded-md px-1.5 text-xs text-ink-2 outline-none focus-visible:ring-2 focus-visible:ring-ring/40"
        >
          <span
            aria-hidden
            className={cn(
              'relative inline-block size-2 rounded-full',
              status === 'open' && 'bg-money',
              (status === 'connecting' || status === 'reconnecting') && 'border-[1.5px] border-caution',
              status === 'idle' &&
                'border-[1.5px] border-ink-3 after:absolute after:start-1/2 after:top-[-2px] after:h-[10px] after:w-[1.5px] after:-translate-x-1/2 after:rotate-45 after:bg-ink-3',
            )}
          />
          <span className="max-xl:sr-only">{t(LABEL[status])}</span>
        </span>
      </TooltipTrigger>
      <TooltipContent>{tip}</TooltipContent>
    </Tooltip>
  )
}
