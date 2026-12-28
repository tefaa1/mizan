import { useQuery } from '@tanstack/react-query'
import type { ReactNode } from 'react'
import { PageHeader, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { t } from '@/i18n'
import { humanize } from '@/lib/format'
import { apiQuery } from '@/lib/query'

type Report = 'ap-aging' | 'advances-and-cash' | 'withholding'
type Json = Record<string, unknown>

/** GET /api/payables/reports/{report} (lane PAY's endpoint, r2a B13). The shape is PAY's; rendered generically here. */
function payablesReportQuery(report: Report) {
  return apiQuery<Json>(['reports', 'payables', report], `/api/payables/reports/${report}`)
}

function cell(value: unknown): ReactNode {
  if (value === null || value === undefined) return '—'
  if (typeof value === 'object') return Object.values(value as Json).map((v) => String(v ?? '')).filter(Boolean).join(' · ')
  return String(value)
}

function JsonTable({ name, rows }: { name: string; rows: Json[] }) {
  const columns = Array.from(new Set(rows.flatMap((row) => Object.keys(row))))
  return (
    <section className="panel overflow-x-auto p-4" data-testid={`payables-report-${name}`}>
      <h2 className="eyebrow mb-2">{humanize(name)}</h2>
      <table className="w-full border-collapse text-[13px] tabular-nums">
        <thead>
          <tr className="border-b border-line text-ink-3">
            {columns.map((column) => (
              <th key={column} className="px-2 py-1 text-start font-medium">
                {humanize(column)}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row, index) => (
            <tr key={index} className="border-b border-line/60">
              {columns.map((column) => (
                <td key={column} className="px-2 py-1">
                  {cell(row[column])}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  )
}

function PayablesReport({ report }: { report: Report }) {
  const query = useQuery(payablesReportQuery(report))
  let body: ReactNode
  if (query.isPending) body = <Skeleton className="h-48 w-full bg-subtle" aria-hidden />
  else if (query.isError) body = <ProblemAlert error={query.error} title={t('reports.payables.loadError')} onRetry={() => void query.refetch()} />
  else {
    const data = query.data
    const tables = Object.entries(data).filter(([, value]) => Array.isArray(value)) as [string, Json[]][]
    const scalars = Object.entries(data).filter(([, value]) => !Array.isArray(value))
    body = (
      <div className="space-y-3">
        {scalars.length > 0 ? (
          <dl className="panel grid grid-cols-2 gap-2 p-4 text-[13px] sm:grid-cols-4">
            {scalars.map(([key, value]) => (
              <div key={key}>
                <dt className="text-ink-3">{humanize(key)}</dt>
                <dd>{cell(value)}</dd>
              </div>
            ))}
          </dl>
        ) : null}
        {tables.map(([name, rows]) => (
          <JsonTable key={name} name={name} rows={rows} />
        ))}
      </div>
    )
  }
  return (
    <div className="space-y-5" data-testid={`report-page-${report}`}>
      <PageHeader title={t(`reports.payables.${report}`)} description={t('reports.payables.summary')} className="mb-3" />
      {body}
    </div>
  )
}

export function ApAgingReportPage() {
  return <PayablesReport report="ap-aging" />
}

export function AdvancesAndCashReportPage() {
  return <PayablesReport report="advances-and-cash" />
}

export function WithholdingReportPage() {
  return <PayablesReport report="withholding" />
}
