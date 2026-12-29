import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { toast } from 'sonner'
import { CodeId } from '@/components/kit/CodeId'
import { Drawer } from '@/components/kit/Drawer'
import { Money, MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { testIdQualifier } from '@/features/reports/period'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { t } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { linesQuery, taxApi, taxKeys, type VatReturn, vatReturnQuery } from './api'
import { TaxStatus } from './shared'

/** Screen 33 detail: boxes, drill-down, watermark, snapshot hash, review / lock / file. */
export function VatReturnPage() {
  const { id = '' } = useParams()
  const client = useQueryClient()
  const q = useQuery(vatReturnQuery(id))
  const [drill, setDrill] = useState<{ box: string; taxCode?: string } | null>(null)
  const [filing, setFiling] = useState(false)
  const [reference, setReference] = useState('')
  const move = useMutation({
    mutationFn: ({ to, ref }: { to: string; ref?: string }) =>
      // without a date the server files on the business date
      taxApi.transition(id, q.data?.version ?? 0, to, ref),
    onSuccess: async (r: VatReturn) => {
      await client.cancelQueries({ queryKey: taxKeys.vatReturn(id), exact: true }) // an older answer must not win
      client.setQueryData(taxKeys.vatReturn(id), r)
    },
    onError: (e) => toast.error(toProblemError(e).title),
  })
  if (q.error) return <ProblemAlert error={q.error} onRetry={() => void q.refetch()} />
  const r = q.data
  if (!r) return null
  const currency = r.currency ?? 'EGP'
  return (
    <div>
      <PageHeader
        eyebrow={t('tax.return.eyebrow')}
        title={`${r.kind ?? ''} ${r.periodCode ?? ''}`}
        meta={<TaxStatus state={r.state} testId="vat-return-state" />}
        actions={
          <div className="flex flex-wrap gap-2">
            {r.state === 'DRAFT' ? (
              <Button variant="outline" data-testid="vat-return-review" disabled={move.isPending} onClick={() => move.mutate({ to: 'REVIEWED' })}>
                {t('tax.return.review')}
              </Button>
            ) : null}
            {r.state === 'REVIEWED' ? (
              <Button data-testid="vat-return-lock" disabled={move.isPending} onClick={() => move.mutate({ to: 'LOCKED' })}>
                {t('tax.return.lock')}
              </Button>
            ) : null}
            {r.state === 'LOCKED' && !filing ? (
              <Button data-testid="vat-return-file" onClick={() => setFiling(true)}>
                {t('tax.return.file')}
              </Button>
            ) : null}
            {r.state === 'LOCKED' && filing ? (
              <>
                <input
                  aria-label={t('tax.return.filingReference')}
                  data-testid="vat-return-filing-reference"
                  className="rounded border border-line px-2 text-[13px]"
                  value={reference}
                  onChange={(e) => setReference(e.target.value)}
                />
                <Button data-testid="vat-return-file-submit" disabled={reference.trim().length < 3 || move.isPending} onClick={() => move.mutate({ to: 'FILED', ref: reference.trim() })}>
                  {t('tax.return.file')}
                </Button>
              </>
            ) : null}
          </div>
        }
      />
      <div className="mb-4 flex flex-wrap gap-4 text-[13px]">
        <span>
          {t('tax.return.net')} <Money minor={r.netMinor ?? 0} currency={currency} strong />
        </span>
        {r.snapshotSha256Hex ? (
          <span>
            {t('tax.return.snapshot')} <CodeId value={r.snapshotSha256Hex} copyable data-testid="vat-return-snapshot-hash" />
          </span>
        ) : null}
        {r.state === 'LOCKED' || r.state === 'FILED' ? (
          <span data-testid="vat-return-ties-out" data-state={String(r.ledgerTiesOut && r.snapshotVerified)}>
            {r.ledgerTiesOut && r.snapshotVerified ? t('tax.return.tiesOut') : t('tax.return.doesNotTieOut')}
          </span>
        ) : null}
        {r.settlementJournalId ? (
          <Link data-testid="vat-return-settlement-journal" to={`/app/journals/${r.settlementJournalId}`}>
            {t('tax.return.settlementJournal')}
          </Link>
        ) : null}
        {r.paymentOpenItemKey ? (
          <Link data-testid="vat-return-tax-payment" data-state={r.taxPayment ? String((r.taxPayment as { state?: string }).state ?? '') : 'NONE'} to={`/app/open-items?key=${encodeURIComponent(r.paymentOpenItemKey)}`}>
            {t('tax.return.taxPayment')}
          </Link>
        ) : null}
      </div>
      <table className="w-full text-[13px]">
        <tbody>
          {(r.boxes ?? []).map((b) => (
            <tr key={b.box} data-testid={`vat-return-box-${testIdQualifier(b.box)}`}>
              <td className="w-12 font-medium">{b.box}</td>
              <td>
                {b.labelEn}
                <span className="mx-2 text-ink-3" dir="rtl">
                  {b.labelAr}
                </span>
              </td>
              <td className="text-ink-3">
                {(b.byTaxCode ?? []).map((c) => (
                  <button
                    key={c.taxCode}
                    type="button"
                    className="me-2 underline"
                    data-testid={`vat-return-box-${testIdQualifier(b.box)}-${testIdQualifier(c.taxCode)}`}
                    onClick={() => setDrill({ box: b.box, taxCode: c.taxCode })}
                  >
                    {c.taxCode}
                  </button>
                ))}
              </td>
              <td>
                <button type="button" className="w-full" onClick={() => setDrill({ box: b.box })} aria-label={b.box}>
                  <MoneyCell minor={b.amountMinor} currency={currency} />
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {drill ? <LinesDrawer id={id} box={drill.box} taxCode={drill.taxCode} currency={currency} onClose={() => setDrill(null)} /> : null}
    </div>
  )
}

function LinesDrawer({ id, box, taxCode, currency, onClose }: { id: string; box: string; taxCode?: string; currency: string; onClose: () => void }) {
  const q = useQuery(linesQuery(id, box, taxCode))
  return (
    <Drawer open onOpenChange={(open) => !open && onClose()} title={`${box}${taxCode ? ` · ${taxCode}` : ''}`} size="lg" data-testid="vat-return-lines">
      {q.error ? <ProblemAlert error={q.error} /> : null}
      <table className="w-full text-[13px]">
        <tbody>
          {(q.data?.lines ?? []).map((l) => (
            <tr key={l.postingId}>
              <td>{l.journalNumber}</td>
              <td>{l.documentDate ? <BusinessDate value={l.documentDate} /> : '—'}</td>
              <td>{l.accountCode}</td>
              <td>{l.taxCode}</td>
              <td><MoneyCell minor={l.amountMinor} currency={currency} /></td>
              <td>
                <span data-testid={`vat-return-line-source-${l.postingId}`}>{l.source?.label ?? l.source?.type}</span>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </Drawer>
  )
}
