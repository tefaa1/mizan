import { useQuery } from '@tanstack/react-query'
import { Clock3 } from 'lucide-react'
import { useNavigate, useParams } from 'react-router'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { checklistQuery, type JournalSummary, latePostingsQuery } from '@/features/close/api'
import { t } from '@/i18n'

/** Screen 35: journals dated in this period that were booked late into a later open period. */
export function LatePostingsPage() {
  const { periodId = '' } = useParams()
  const navigate = useNavigate()
  const checklist = useQuery(checklistQuery(periodId))
  const journals = useQuery(latePostingsQuery(periodId))
  const code = checklist.data?.period.code ?? ''
  const rows = (journals.data?.items ?? []).filter((j) => j.late)
  const columns: DataTableColumn<JournalSummary>[] = [
    { id: 'number', header: t('close.late.col.number'), width: 150, cell: (j) => <span className="code-id">{j.number ?? '—'}</span> },
    { id: 'date', header: t('close.late.col.date'), width: 130, cell: (j) => (j.documentDate ? <BusinessDate value={j.documentDate} /> : null) },
    { id: 'original', header: t('close.late.col.original'), width: 120, cell: () => code },
    { id: 'period', header: t('close.late.col.period'), width: 110, cell: (j) => j.periodCode },
    { id: 'source', header: t('close.late.col.source'), minWidth: 200, cell: (j) => `${j.sourceModule ?? ''} ${j.sourceType ?? ''}` },
    { id: 'amount', header: t('close.late.col.amount'), numeric: true, width: 160, cell: (j) => <MoneyCell minor={j.totalDebitMinor ?? 0} currency={j.currency ?? 'EGP'} /> },
  ]
  return (
    <div>
      <PageHeader eyebrow={t('close.eyebrow')} title={t('close.late.title', { code })} description={t('close.late.summary')} />
      <DataTable
        data-testid="close-late-postings"
        label={t('close.late.title', { code })}
        columns={columns}
        rows={rows}
        getRowId={(j) => j.id ?? ''}
        rowTestId={(j) => `close-late-posting-${j.id}`}
        loading={journals.isPending}
        error={journals.error}
        onRetry={() => void journals.refetch()}
        onRowActivate={(j) => j.id && void navigate(`/app/journals/${j.id}`)}
        empty={{ icon: Clock3, title: t('close.late.empty') }}
      />
    </div>
  )
}
