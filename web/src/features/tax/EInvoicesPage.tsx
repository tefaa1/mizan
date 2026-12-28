import { useMutation, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { toast } from 'sonner'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { EmptyState } from '@/components/kit/EmptyState'
import { MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { einvoicesQuery, taxApi } from './api'
import { EInvoiceTabs, TaxStatus } from './shared'

const DIRECTIONS = ['RECEIVED', 'SENT'] as const

/** Screen 34: e-invoices received (ETA sync, KSA evidence) and sent (ETA, e-receipt CSV). */
export function EInvoicesPage() {
  const [direction, setDirection] = useState<(typeof DIRECTIONS)[number]>('RECEIVED')
  const list = useQuery(einvoicesQuery({ direction }))
  const sync = useMutation({
    mutationFn: () => taxApi.sync(direction),
    onSuccess: (r) => toast.success(r.status === 'ALREADY_QUEUED' ? t('tax.sync.already') : t('tax.sync.queued')),
    onError: (e) => toast.error(toProblemError(e).title),
  })
  const items = list.data?.items ?? []
  return (
    <div>
      <PageHeader
        title={t('tax.einvoices.title')}
        description={t('tax.einvoices.summary')}
        meta={<span className="text-[12px] text-ink-3" data-testid="einvoices-mock-label">{t('tax.mockProvider')}</span>}
        actions={
          <Button data-testid="einvoices-sync" onClick={() => sync.mutate()} disabled={sync.isPending}>
            {t('tax.sync.action')}
          </Button>
        }
      />
      <EInvoiceTabs />
      <div className="mb-3 flex gap-2">
        {DIRECTIONS.map((d) => (
          <Button key={d} size="sm" variant={d === direction ? 'default' : 'outline'} data-testid={`einvoices-direction-${d}`} onClick={() => setDirection(d)}>
            {t(d === 'RECEIVED' ? 'tax.direction.RECEIVED' : 'tax.direction.SENT')}
          </Button>
        ))}
      </div>
      {list.error ? <ProblemAlert error={list.error} onRetry={() => void list.refetch()} /> : null}
      {!list.isLoading && items.length === 0 ? <EmptyState title={t('tax.einvoices.empty')} /> : null}
      {items.length > 0 ? (
        <table className="w-full text-[13px]" data-testid="einvoices-table">
          <thead>
            <tr className="text-start text-ink-3">
              <th className="text-start">{t('tax.col.issued')}</th>
              <th className="text-start">{t('tax.col.number')}</th>
              <th className="text-start">{t('tax.col.counterparty')}</th>
              <th className="text-start">{t('tax.col.source')}</th>
              <th className="text-end">{t('tax.col.net')}</th>
              <th className="text-end">{t('tax.col.vat')}</th>
              <th className="text-start">{t('tax.col.status')}</th>
            </tr>
          </thead>
          <tbody>
            {items.map((d) => (
              <tr key={d.id} data-testid={`einvoice-row-${d.internalId}`}>
                <td><BusinessDate value={d.issuedOn ?? ''} /></td>
                <td>{d.internalId}</td>
                <td>{direction === 'RECEIVED' ? d.issuerName : (d.receiverName ?? d.orderReference ?? '')}</td>
                <td>{d.source}</td>
                <td><MoneyCell minor={d.netMinor ?? 0} currency={d.currency ?? 'EGP'} /></td>
                <td><MoneyCell minor={d.vatMinor ?? 0} currency={d.currency ?? 'EGP'} /></td>
                <td><TaxStatus state={d.status ?? d.evidenceStatus} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : null}
    </div>
  )
}
