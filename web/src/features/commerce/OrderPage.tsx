import { useQueries, useQuery } from '@tanstack/react-query'
import { Package } from 'lucide-react'
import { useParams, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { EmptyState } from '@/components/kit/EmptyState'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Spinner } from '@/components/ui/spinner'
import { journeyQuery, type OrderDetail, orderQuery } from '@/features/commerce/api'
import { firstOccurrences } from '@/features/commerce/journey-model'
import { ShipmentJourney } from '@/features/commerce/MoneyJourney'
import { ORDER_STATUS } from '@/features/commerce/statuses'
import { t, tOr } from '@/i18n'

/** Screen 6 (PRODUCT 10.4): the order, its lines, and the money journey of every shipment. */
export function OrderPage() {
  const { id = '' } = useParams()
  const [params] = useSearchParams()
  const focusShipment = params.get('shipment')
  const order = useQuery(orderQuery(id))

  if (order.isPending) {
    return (
      <div className="flex items-center gap-2 p-6 text-sm text-ink-2" role="status">
        <Spinner /> {t('commerce.order.loading')}
      </div>
    )
  }
  if (order.error || !order.data) {
    return (
      <div className="flex flex-col gap-4">
        <PageHeader title={t('commerce.order.title')} description={t('commerce.order.summary')} />
        <ProblemAlert error={order.error} title={order.error ? undefined : t('commerce.order.notFound')} onRetry={() => void order.refetch()} />
      </div>
    )
  }
  return <Order order={order.data} focusShipment={focusShipment} />
}

function Order({ order, focusShipment }: { order: OrderDetail; focusShipment: string | null }) {
  const shipments = [...order.shipments].sort((a, b) => (a.id === focusShipment ? -1 : b.id === focusShipment ? 1 : 0))
  const journeys = useQueries({ queries: shipments.map((shipment) => journeyQuery(shipment.id)) })
  const firsts = firstOccurrences(journeys.map((journey) => journey.data))
  const money = (minor: number | undefined) => (minor !== undefined ? <Money minor={minor} currency={order.currency} /> : '—')

  return (
    <div className="flex flex-col gap-4" data-testid="order-page">
      <PageHeader
        title={order.orderNumber}
        eyebrow={t('commerce.order.eyebrow')}
        description={t('commerce.order.summary')}
        meta={
          <span className="flex flex-wrap items-center gap-2">
            <StatusChip {...statusChipProps(ORDER_STATUS, order.status)} size="md" data-testid="order-status" />
            {order.referenceOnly ? <StatusChip tone="neutral" label={t('commerce.orders.referenceOnly')} title={t('commerce.orders.referenceOnlyHint')} /> : null}
          </span>
        }
      />
      <div className="grid gap-4 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
        <section className="panel p-4" aria-label={t('commerce.order.eyebrow')}>
          <KeyValue
            items={[
              { label: t('commerce.order.orderedOn'), value: <BusinessDate value={order.orderedOn} /> },
              { label: t('commerce.order.payment'), value: tOr(`commerce.payment.${order.paymentMethod}`, order.paymentMethod) },
              { label: t('commerce.order.customer'), value: <BidiText>{order.customerLabel ?? '—'}</BidiText> },
              { label: t('commerce.order.city'), value: <BidiText>{[order.city, order.governorate].filter(Boolean).join(', ') || '—'}</BidiText> },
              { label: t('commerce.order.channel'), value: order.channel },
              { label: t('commerce.order.externalId'), value: <CodeId value={order.externalId} />, mono: true },
              { label: t('commerce.order.subtotal'), value: money(order.subtotalMinor), numeric: true },
              { label: t('commerce.order.discount'), value: money(order.discountMinor), numeric: true },
              { label: t('commerce.order.shipping'), value: money(order.shippingGrossMinor), numeric: true },
              { label: t('commerce.order.tax'), value: money(order.taxMinor), numeric: true },
              { label: t('commerce.order.total'), value: order.totalMinor !== undefined ? <Money minor={order.totalMinor} currency={order.currency} strong data-testid="order-total" /> : '—', numeric: true },
            ]}
          />
        </section>
        <section className="panel min-w-0 overflow-x-auto p-4" aria-labelledby="order-lines-title">
          <h2 id="order-lines-title" className="mb-2 text-sm font-semibold">
            {t('commerce.order.lines')}
          </h2>
          <table className="w-full text-sm" data-testid="order-lines">
            <thead>
              <tr className="border-b border-line text-xs text-ink-3">
                <th scope="col" className="py-1.5 text-start font-medium">
                  {t('commerce.order.col.sku')}
                </th>
                <th scope="col" className="py-1.5 text-start font-medium">
                  {t('commerce.order.col.title')}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t('commerce.order.col.qty')}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t('commerce.order.col.delivered')}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t('commerce.order.col.returned')}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t('commerce.order.col.price')}
                </th>
                <th scope="col" className="py-1.5 text-end font-medium">
                  {t('commerce.order.col.net')}
                </th>
              </tr>
            </thead>
            <tbody>
              {order.lines.map((line) => (
                <tr key={line.id} className="border-b border-line last:border-b-0">
                  <td className="py-1.5 font-mono text-xs">{line.sku}</td>
                  <td className="py-1.5">
                    <BidiText>{line.title}</BidiText>
                  </td>
                  <td className="py-1.5 text-end">
                    <Num value={line.qty} />
                  </td>
                  <td className="py-1.5 text-end">
                    <Num value={line.deliveredQty} />
                  </td>
                  <td className="py-1.5 text-end">
                    <Num value={line.returnedQty} />
                  </td>
                  <td className="py-1.5 text-end">{line.unitPriceMinor !== undefined ? <Money minor={line.unitPriceMinor} currency={order.currency} showCurrency={false} /> : '—'}</td>
                  <td className="py-1.5 text-end">{line.netMinor !== undefined ? <Money minor={line.netMinor} currency={order.currency} showCurrency={false} /> : '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      </div>

      <section aria-labelledby="order-journey-title" className="flex flex-col gap-3" data-testid="order-money-journey">
        <div>
          <h2 id="order-journey-title" className="text-base font-semibold">
            {t('commerce.order.journeyTitle')}
          </h2>
          <p className="text-sm text-ink-3">{t('commerce.order.journeyHint')}</p>
        </div>
        {shipments.length === 0 ? (
          <EmptyState icon={Package} title={t('commerce.order.noShipments')} description={t('commerce.order.noShipmentsHint')} />
        ) : (
          shipments.map((shipment, index) => (
            <ShipmentJourney
              key={shipment.id}
              shipment={shipment}
              journey={journeys[index]?.data}
              loading={journeys[index]?.isPending ?? true}
              error={journeys[index]?.error}
              onRetry={() => void journeys[index]?.refetch()}
              firstJournals={firsts.journals}
              firstItems={firsts.items}
            />
          ))
        )}
      </section>
    </div>
  )
}
