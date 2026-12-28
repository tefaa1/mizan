import { useQuery } from '@tanstack/react-query'
import { CalendarCheck } from 'lucide-react'
import { Navigate } from 'react-router'
import { EmptyState } from '@/components/kit/EmptyState'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { defaultPeriod, periodsQuery } from '@/features/close/api'
import { t } from '@/i18n'

/** `/app/close`: opens the earliest regular period that is not closed (r2b 8, screen 35). */
export function ClosePage() {
  const periods = useQuery(periodsQuery())
  if (periods.error) return <ProblemAlert error={periods.error} onRetry={() => void periods.refetch()} />
  if (periods.isPending) return <PageHeader eyebrow={t('close.eyebrow')} title={t('close.nav.close')} />
  const period = defaultPeriod(periods.data.items ?? [])
  if (period?.id) return <Navigate to={`/app/close/${period.id}`} replace />
  return (
    <div>
      <PageHeader eyebrow={t('close.eyebrow')} title={t('close.nav.close')} />
      <EmptyState icon={CalendarCheck} title={t('close.checklist.noPeriod')} />
    </div>
  )
}
