import { useInfiniteQuery } from '@tanstack/react-query'
import { History, PackageSearch } from 'lucide-react'
import { useDeferredValue } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { MoneyCell } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { MONEY_STATES, type OrderSummary, ORDER_STATUSES, ordersQuery, SHIPMENT_KINDS, SHIPMENT_STATUSES, type Shipment, shipmentsQuery } from '@/features/commerce/api'
import { MONEY_STATE, ORDER_STATUS, SHIPMENT_STATUS } from '@/features/commerce/statuses'
import { partyName, useParties } from '@/features/intake/parties'
import { NativeSelect } from '@/features/intake/ui'
import { t, tOr } from '@/i18n'
import type { QueryParams } from '@/lib/api'
import { flattenPages } from '@/lib/query'

const FILTER_KEYS = ['q', 'provider', 'status', 'moneyState', 'kind', 'ref', 'payment', 'channel'] as const

function ReferenceBadge() {
  return (
    <span title={t('commerce.orders.referenceOnlyHint')} className="inline-flex items-center gap-1 rounded-sm border border-line-strong px-1 text-[10px] font-medium text-ink-2">
      <History aria-hidden className="size-3" />
      {t('commerce.orders.referenceOnly')}
    </span>
  )
}

const CHANNELS = ['SHOPIFY', 'SALLA'] as const

/** Screen 5 (PRODUCT 10.4): shipments (default) or orders, filtered on the server, opening the money journey. */
export function OrdersPage() {
  const navigate = useNavigate()
  const parties = useParties()
  const [params, setParams] = useSearchParams()
  const view = params.get('view') === 'orders' ? 'orders' : 'shipments'
  const search = useDeferredValue((params.get('q') ?? '').trim())
  const provider = params.get('provider') ?? ''
  const status = params.get('status') ?? ''
  const moneyState = params.get('moneyState') ?? ''
  const kind = params.get('kind') ?? ''
  const ref = params.get('ref') ?? ''
  const payment = params.get('payment') ?? ''
  const channel = params.get('channel') ?? ''

  const setParam = (key: string, value: string) => {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    setParams(next, { replace: true })
  }
  const clearFilters = () => {
    const next = new URLSearchParams(params)
    for (const key of FILTER_KEYS) next.delete(key)
    setParams(next, { replace: true })
  }
  const filtered = FILTER_KEYS.some((key) => params.get(key))

  const referenceOnly = ref === 'only' ? true : ref === 'live' ? false : undefined
  const shipmentFilters: QueryParams = {
    q: search || undefined,
    providerPartyId: provider || undefined,
    status: status || undefined,
    moneyState: moneyState || undefined,
    kind: kind || undefined,
    referenceOnly,
  }
  const orderFilters: QueryParams = { q: search || undefined, status: status || undefined, paymentMethod: payment || undefined, channel: channel || undefined, referenceOnly }
  const shipments = useInfiniteQuery({ ...shipmentsQuery(shipmentFilters), enabled: view === 'shipments' })
  const orders = useInfiniteQuery({ ...ordersQuery(orderFilters), enabled: view === 'orders' })

  const shipmentColumns: DataTableColumn<Shipment>[] = [
    {
      id: 'awb',
      header: t('commerce.orders.col.awb'),
      width: 170,
      cell: (shipment) => (
        <span className="flex items-center gap-1.5">
          <CodeId value={shipment.awb} />
          {shipment.referenceOnly ? <ReferenceBadge /> : null}
        </span>
      ),
    },
    { id: 'order', header: t('commerce.orders.col.order'), width: 110, cell: (shipment) => <span className="font-mono text-xs">{shipment.orderNumber}</span> },
    { id: 'kind', header: t('commerce.orders.col.kind'), width: 130, cell: (shipment) => tOr(`commerce.kind.${shipment.kind}`, shipment.kind) },
    {
      id: 'provider',
      header: t('commerce.orders.col.provider'),
      minWidth: 150,
      cell: (shipment) => <BidiText className="truncate">{shipment.providerPartyId ? partyName(parties.byId.get(shipment.providerPartyId)) : (shipment.providerCode ?? '—')}</BidiText>,
    },
    { id: 'status', header: t('commerce.orders.col.status'), width: 160, cell: (shipment) => <StatusChip {...statusChipProps(SHIPMENT_STATUS, shipment.status)} /> },
    {
      id: 'money',
      header: t('commerce.orders.col.money'),
      width: 190,
      cell: (shipment) => <StatusChip {...statusChipProps(MONEY_STATE, shipment.moneyState)} data-testid={`orders-money-state-${shipment.id}`} />,
    },
    {
      id: 'cod',
      header: t('commerce.orders.col.cod'),
      width: 130,
      numeric: true,
      cell: (shipment) => {
        const minor = shipment.codDueMinor ?? shipment.finalCodMinor ?? shipment.expectedCodMinor
        return minor !== undefined ? <MoneyCell minor={minor} currency={shipment.currency} showCurrency={false} /> : '—'
      },
    },
    { id: 'delivered', header: t('commerce.orders.col.delivered'), width: 120, cell: (shipment) => <BusinessDate value={shipment.deliveredOn ?? shipment.returnedOn} /> },
  ]

  const orderColumns: DataTableColumn<OrderSummary>[] = [
    {
      id: 'order',
      header: t('commerce.orders.col.order'),
      width: 150,
      cell: (order) => (
        <span className="flex items-center gap-1.5">
          <span className="font-mono text-xs font-medium">{order.orderNumber}</span>
          {order.referenceOnly ? <ReferenceBadge /> : null}
        </span>
      ),
    },
    { id: 'date', header: t('commerce.orders.col.date'), width: 120, cell: (order) => <BusinessDate value={order.orderedOn} /> },
    { id: 'customer', header: t('commerce.orders.col.customer'), minWidth: 160, cell: (order) => <BidiText className="truncate">{order.customerLabel ?? '—'}</BidiText> },
    { id: 'city', header: t('commerce.orders.col.city'), width: 130, cell: (order) => <BidiText className="truncate">{order.city ?? order.governorate ?? '—'}</BidiText> },
    { id: 'payment', header: t('commerce.orders.col.payment'), width: 140, cell: (order) => tOr(`commerce.payment.${order.paymentMethod}`, order.paymentMethod) },
    { id: 'total', header: t('commerce.orders.col.total'), width: 130, numeric: true, cell: (order) => (order.totalMinor !== undefined ? <MoneyCell minor={order.totalMinor} currency={order.currency} showCurrency={false} /> : '—') },
    { id: 'status', header: t('commerce.orders.col.status'), width: 160, cell: (order) => <StatusChip {...statusChipProps(ORDER_STATUS, order.status)} /> },
    {
      id: 'money',
      header: t('commerce.orders.col.money'),
      width: 190,
      cell: (order) => (order.forwardShipment ? <StatusChip {...statusChipProps(MONEY_STATE, order.forwardShipment.moneyState)} /> : <span className="text-ink-3">—</span>),
    },
    { id: 'shipments', header: t('commerce.orders.col.shipments'), width: 96, numeric: true, cell: (order) => <Num value={order.shipmentCount} /> },
  ]

  const statusOptions = view === 'orders' ? ORDER_STATUSES : SHIPMENT_STATUSES

  return (
    <div className="flex flex-col gap-4">
      <PageHeader title={t('commerce.orders.title')} description={t('commerce.orders.summary')} />
      <div className="flex flex-wrap items-end gap-3" role="search">
        <div className="flex flex-col gap-1">
          <span className="text-xs font-medium text-ink-2" id="orders-view-label">
            {t('commerce.orders.view')}
          </span>
          <ToggleGroup
            type="single"
            variant="outline"
            size="sm"
            value={view}
            aria-labelledby="orders-view-label"
            onValueChange={(value) => {
              if (!value) return
              const next = new URLSearchParams(params)
              if (value === 'orders') next.set('view', 'orders')
              else next.delete('view')
              next.delete('status')
              setParams(next, { replace: true })
            }}
          >
            <ToggleGroupItem value="shipments" data-testid="orders-view-shipments">
              {t('commerce.orders.view.shipments')}
            </ToggleGroupItem>
            <ToggleGroupItem value="orders" data-testid="orders-view-orders">
              {t('commerce.orders.view.orders')}
            </ToggleGroupItem>
          </ToggleGroup>
        </div>
        <label className="flex min-w-56 flex-1 flex-col gap-1 text-xs font-medium text-ink-2 sm:max-w-72">
          {t('commerce.orders.search')}
          <Input type="search" value={params.get('q') ?? ''} onChange={(event) => setParam('q', event.target.value)} className="h-8" data-testid="orders-search" />
        </label>
        <label className="flex w-36 flex-col gap-1 text-xs font-medium text-ink-2">
          {t('commerce.orders.filter.channel')}
          <NativeSelect
            value={channel}
            onChange={(event) => {
              // The channel is a property of the order: choosing one shows the orders.
              const next = new URLSearchParams(params)
              if (event.target.value) {
                next.set('channel', event.target.value)
                next.set('view', 'orders')
                next.delete('status')
              } else next.delete('channel')
              setParams(next, { replace: true })
            }}
            data-testid="commerce-filter-channel"
          >
            <option value="">{t('commerce.orders.filter.all')}</option>
            {CHANNELS.map((code) => (
              <option key={code} value={code}>
                {t(`commerce.channel.${code}`)}
              </option>
            ))}
          </NativeSelect>
        </label>
        {view === 'shipments' ? (
          <label className="flex w-48 flex-col gap-1 text-xs font-medium text-ink-2">
            {t('commerce.orders.filter.provider')}
            <NativeSelect value={provider} onChange={(event) => setParam('provider', event.target.value)} data-testid="orders-filter-provider">
              <option value="">{t('commerce.orders.filter.all')}</option>
              {parties.providers.map((party) => (
                <option key={party.id} value={party.id}>
                  {partyName(party)}
                </option>
              ))}
            </NativeSelect>
          </label>
        ) : null}
        <label className="flex w-44 flex-col gap-1 text-xs font-medium text-ink-2">
          {t('commerce.orders.filter.status')}
          <NativeSelect value={status} onChange={(event) => setParam('status', event.target.value)} data-testid="orders-filter-status">
            <option value="">{t('commerce.orders.filter.all')}</option>
            {statusOptions.map((code) => (
              <option key={code} value={code}>
                {tOr(`commerce.${view === 'orders' ? 'orderStatus' : 'shipmentStatus'}.${code}`, code)}
              </option>
            ))}
          </NativeSelect>
        </label>
        {view === 'shipments' ? (
          <>
            <label className="flex w-48 flex-col gap-1 text-xs font-medium text-ink-2">
              {t('commerce.orders.filter.moneyState')}
              <NativeSelect value={moneyState} onChange={(event) => setParam('moneyState', event.target.value)} data-testid="orders-filter-money-state">
                <option value="">{t('commerce.orders.filter.all')}</option>
                {MONEY_STATES.map((code) => (
                  <option key={code} value={code}>
                    {t(MONEY_STATE[code].label)}
                  </option>
                ))}
              </NativeSelect>
            </label>
            <label className="flex w-40 flex-col gap-1 text-xs font-medium text-ink-2">
              {t('commerce.orders.filter.kind')}
              <NativeSelect value={kind} onChange={(event) => setParam('kind', event.target.value)} data-testid="orders-filter-kind">
                <option value="">{t('commerce.orders.filter.all')}</option>
                {SHIPMENT_KINDS.map((code) => (
                  <option key={code} value={code}>
                    {tOr(`commerce.kind.${code}`, code)}
                  </option>
                ))}
              </NativeSelect>
            </label>
          </>
        ) : (
          <label className="flex w-44 flex-col gap-1 text-xs font-medium text-ink-2">
            {t('commerce.orders.filter.payment')}
            <NativeSelect value={payment} onChange={(event) => setParam('payment', event.target.value)} data-testid="orders-filter-payment">
              <option value="">{t('commerce.orders.filter.all')}</option>
              <option value="COD">{t('commerce.payment.COD')}</option>
              <option value="PREPAID">{t('commerce.payment.PREPAID')}</option>
            </NativeSelect>
          </label>
        )}
        <label className="flex w-48 flex-col gap-1 text-xs font-medium text-ink-2">
          {t('commerce.orders.filter.reference')}
          <NativeSelect value={ref} onChange={(event) => setParam('ref', event.target.value)} data-testid="orders-filter-reference">
            <option value="">{t('commerce.orders.filter.all')}</option>
            <option value="only">{t('commerce.orders.filter.referenceOnly')}</option>
            <option value="live">{t('commerce.orders.filter.live')}</option>
          </NativeSelect>
        </label>
        {filtered ? (
          <Button variant="ghost" size="sm" onClick={clearFilters} data-testid="orders-clear-filters">
            {t('commerce.orders.filter.clear')}
          </Button>
        ) : null}
      </div>

      {view === 'shipments' ? (
        <DataTable
          label={t('commerce.orders.shipments.label')}
          columns={shipmentColumns}
          rows={flattenPages(shipments.data)}
          getRowId={(shipment) => shipment.id}
          rowTestId={(shipment) => `orders-shipment-${shipment.id}`}
          loading={shipments.isPending}
          error={shipments.error}
          onRetry={() => void shipments.refetch()}
          hasMore={shipments.hasNextPage}
          onLoadMore={() => void shipments.fetchNextPage()}
          loadingMore={shipments.isFetchingNextPage}
          onRowActivate={(shipment) => void navigate(`/app/orders/${shipment.orderId}?shipment=${shipment.id}`)}
          empty={{ title: t('commerce.orders.empty'), description: t('commerce.orders.emptyHint'), icon: PackageSearch }}
          data-testid="orders-shipments"
        />
      ) : (
        <DataTable
          label={t('commerce.orders.orders.label')}
          columns={orderColumns}
          rows={flattenPages(orders.data)}
          getRowId={(order) => order.id}
          rowTestId={(order) => `orders-row-${order.id}`}
          loading={orders.isPending}
          error={orders.error}
          onRetry={() => void orders.refetch()}
          hasMore={orders.hasNextPage}
          onLoadMore={() => void orders.fetchNextPage()}
          loadingMore={orders.isFetchingNextPage}
          onRowActivate={(order) => void navigate(`/app/orders/${order.id}`)}
          empty={{ title: t('commerce.orders.emptyOrders'), description: t('commerce.orders.emptyHint'), icon: PackageSearch }}
          data-testid="orders-orders"
        />
      )}
    </div>
  )
}
