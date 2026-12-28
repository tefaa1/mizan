import type { PeriodStatus } from '@/features/close/api'
import { t } from '@/i18n'

export type PeriodAction = { to: PeriodStatus; label: string; description: string; testId: string; tone: 'default' | 'danger' }

/** Which period transitions the session may start from a status (r2b 7.1). */
export function periodActions(status: PeriodStatus, isLatestClosed: boolean, can: (p: string) => boolean): PeriodAction[] {
  const out: PeriodAction[] = []
  if (status === 'OPEN' && can('close:close'))
    out.push({ to: 'SOFT_CLOSED', label: t('close.softClose'), description: t('close.softClose.description'), testId: 'close-soft-close', tone: 'default' })
  if ((status === 'SOFT_CLOSED' || status === 'REOPENED') && can('close:close'))
    out.push({ to: 'CLOSED', label: t('close.close'), description: t('close.close.description'), testId: 'close-close', tone: 'default' })
  if (status === 'CLOSED' && isLatestClosed && can('periods:reopen'))
    out.push({ to: 'REOPENED', label: t('close.reopen'), description: t('close.reopen.description'), testId: 'close-reopen', tone: 'danger' })
  return out
}
