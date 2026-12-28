import { useInfiniteQuery } from '@tanstack/react-query'
import { PackageSearch } from 'lucide-react'
import { useMemo } from 'react'
import { Link, useNavigate } from 'react-router'
import { BusinessDate, CodeId, DataTable, type DataTableColumn, Drawer, MoneyCell, StatusChip, statusChipProps } from '@/components/kit'
import { type DrillQuery, drillShipmentsQuery, type ShipmentSummary } from '@/features/reports/api'
import { rangeLabel, testIdQualifier } from '@/features/reports/period'
import { MONEY_STATE } from '@/features/reports/statuses'
import { t, tOr } from '@/i18n'
import { humanize } from '@/lib/format'
import { flattenPages } from '@/lib/query'

type ShipmentsDrillDownProps = {
  open: boolean
  onOpenChange: (open: boolean) => void
  /** Label of the band ("Unexplained"). */
  bandLabel: string
  query: DrillQuery | null
  /** Prefix of the drawer's test ids (`cockpit-drill`, `reports-drill`). */
  testId: string
}

function kindLabel(kind: string): string {
  return tOr(`reports.kind.${kind}`, humanize(kind))
}

/** The shipments behind a waterfall band; a row opens its order (money journey). */
export function ShipmentsDrillDown({ open, onOpenChange, bandLabel, query, testId }: ShipmentsDrillDownProps) {
  const navigate = useNavigate()
  const shipments = useInfiniteQuery({ ...drillShipmentsQuery(query ?? {}), enabled: open && query !== null })
  const rows = flattenPages(shipments.data)

  const columns = useMemo<DataTableColumn<ShipmentSummary>[]>(
    () => [
      { id: 'awb', header: t('reports.drill.col.awb'), width: 150, cell: (row) => <CodeId value={row.awb} /> },
      {
        id: 'order',
        header: t('reports.drill.col.order'),
        width: 120,
        cell: (row) => (
          <Link to={`/app/orders/${row.orderId}`} className="code-id text-ink underline-offset-2 hover:underline">
            {row.orderNumber}
          </Link>
        ),
      },
      { id: 'provider', header: t('reports.drill.col.provider'), width: 110, cell: (row) => row.carrierCode ?? row.providerCode ?? '—' },
      { id: 'kind', header: t('reports.drill.col.kind'), width: 120, cell: (row) => kindLabel(row.kind) },
      { id: 'state', header: t('reports.drill.col.state'), width: 150, cell: (row) => <StatusChip {...statusChipProps(MONEY_STATE, row.moneyState)} /> },
      { id: 'delivered', header: t('reports.drill.col.delivered'), width: 110, cell: (row) => <BusinessDate value={row.deliveredOn} /> },
      {
        id: 'cod',
        header: t('reports.drill.col.cod'),
        numeric: true,
        minWidth: 130,
        cell: (row) => {
          const minor = row.finalCodMinor ?? row.codDueMinor ?? row.expectedCodMinor
          return typeof minor === 'number' ? <MoneyCell minor={minor} currency={row.currency} /> : '—'
        },
      },
    ],
    [],
  )

  const filters: string[] = []
  if (query?.kind) filters.push(t('reports.drill.filterKind', { kind: kindLabel(query.kind) }))
  if (query?.moneyState) filters.push(t('reports.drill.filterState', { state: statusChipProps(MONEY_STATE, query.moneyState).label }))
  if (query?.from || query?.to) filters.push(t('reports.drill.filterPickup', { range: rangeLabel(query.from, query.to) }))

  return (
    <Drawer
      open={open}
      onOpenChange={onOpenChange}
      size="lg"
      eyebrow={t('reports.drill.eyebrow')}
      title={t('reports.drill.title', { band: bandLabel })}
      description={t('reports.drill.description')}
      data-testid={testId}
    >
      <div className="space-y-3">
        {filters.length > 0 ? (
          <ul className="flex flex-wrap gap-1.5" aria-label={t('reports.drill.eyebrow')}>
            {filters.map((filter) => (
              <li key={filter} className="rounded-md border border-line bg-subtle px-2 py-0.5 text-xs text-ink-2">
                {filter}
              </li>
            ))}
          </ul>
        ) : null}
        <DataTable
          label={t('reports.drill.tableLabel')}
          columns={columns}
          rows={rows}
          getRowId={(row) => row.id}
          loading={shipments.isPending && open}
          error={shipments.error}
          onRetry={() => void shipments.refetch()}
          hasMore={shipments.hasNextPage}
          onLoadMore={() => void shipments.fetchNextPage()}
          loadingMore={shipments.isFetchingNextPage}
          onRowActivate={(row) => void navigate(`/app/orders/${row.orderId}`)}
          rowTestId={(row) => `${testId}-row-${testIdQualifier(row.awb)}`}
          maxHeight="min(60vh, 560px)"
          empty={{ icon: PackageSearch, title: t('reports.drill.empty'), description: t('reports.drill.emptyDetail') }}
        />
      </div>
    </Drawer>
  )
}
