import { useQuery } from '@tanstack/react-query'
import { queryOptions } from '@tanstack/react-query'
import { Package } from 'lucide-react'
import { EmptyState, Money, PageHeader, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { testIdQualifier } from '@/features/reports/period'
import { t } from '@/i18n'
import { apiGet } from '@/lib/api'
import { landedRows, type ProductPage } from './landed'

const landedQuery = queryOptions({
  queryKey: ['profitability', 'landed-costs'] as const,
  queryFn: ({ signal }) => apiGet<ProductPage>('/api/products', { query: { include: 'costs', costSource: 'LANDED', size: 200 }, signal }),
})

/** Landed costs by consignment (`/app/profitability/landed-costs`, r2c 8.3). */
export function LandedCostsPage() {
  const query = useQuery(landedQuery)
  const rows = landedRows(query.data)
  return (
    <div>
      <PageHeader title={t('profitability.landed.title')} description={t('profitability.landed.summary')} />
      {query.isPending ? (
        <Skeleton className="h-40 w-full bg-subtle" aria-hidden />
      ) : query.isError ? (
        <ProblemAlert error={query.error} title={t('profitability.loadError')} onRetry={() => void query.refetch()} />
      ) : rows.length === 0 ? (
        <EmptyState icon={Package} title={t('profitability.landed.empty')} />
      ) : (
        <div className="overflow-x-auto rounded border border-line">
          <table className="w-full text-[13px]" data-testid="profitability-landed-table">
            <thead className="bg-subtle text-ink-3">
              <tr>
                {(['consignment', 'sku', 'effectiveFrom', 'previousCost', 'onHand', 'qty', 'allocations', 'newCost'] as const).map((col) => (
                  <th key={col} className="px-2 py-1.5 text-start font-medium">
                    {t(`profitability.landed.col.${col}`)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr key={`${row.consignmentRef}-${row.sku}`} className="border-t border-line" data-testid={`profitability-landed-row-${testIdQualifier(row.sku)}`}>
                  <td className="px-2 py-1">{row.consignmentRef}</td>
                  <td className="px-2 py-1">{row.sku}</td>
                  <td className="px-2 py-1">{row.effectiveFrom}</td>
                  <td className="px-2 py-1 text-end">
                    <Money minor={row.previousCostMinor} currency={row.currency} />
                  </td>
                  <td className="px-2 py-1 text-end tabular-nums">{row.onHandQty}</td>
                  <td className="px-2 py-1 text-end tabular-nums">{row.consignmentQty}</td>
                  <td className="px-2 py-1">
                    {row.allocations.map((a) => (
                      <div key={a.component} data-testid={`profitability-landed-allocation-${row.sku}-${a.component}`}>
                        {`${a.component} (${a.bills.join(', ')}): `}
                        <Money minor={a.allocatedMinor} currency={row.currency} />
                      </div>
                    ))}
                  </td>
                  <td className="px-2 py-1 text-end font-semibold" data-testid={`profitability-landed-cost-${row.sku}`}>
                    <Money minor={row.newCostMinor} currency={row.currency} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  )
}
