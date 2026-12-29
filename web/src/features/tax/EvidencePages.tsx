import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { toast } from 'sonner'
import { EmptyState } from '@/components/kit/EmptyState'
import { MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { testIdQualifier } from '@/features/reports/period'
import { t } from '@/i18n'
import { humanize } from '@/lib/format'
import { toProblemError } from '@/lib/api'
import {
  COVERAGE_REASONS,
  type CoverageFinding,
  coverageQuery,
  einvoicesQuery,
  type EvidenceResult,
  feeInvoicesQuery,
  findingId,
  ksaBillsQuery,
  periodsQuery,
  taxApi,
  taxKeys,
} from './api'
import { EInvoiceTabs, TaxStatus } from './shared'

/** Screen 34: fee-invoice tie-out per provider and month. */
export function TieOutPage() {
  const client = useQueryClient()
  const [keyMonth, setKeyMonth] = useState('')
  const q = useQuery(feeInvoicesQuery(keyMonth))
  const confirm = useMutation({
    mutationFn: ({ key, documentId }: { key: string; documentId: string }) => taxApi.confirmFeeInvoice(key, documentId),
    onSuccess: () => void client.invalidateQueries({ queryKey: taxKeys.all }),
    onError: (e) => toast.error(toProblemError(e).title),
  })
  const rows = q.data?.feeInvoices ?? []
  return (
    <div>
      <PageHeader
        title={t('tax.tieout.title')}
        description={t('tax.tieout.summary')}
        actions={
          <input
            type="month"
            aria-label={t('tax.tieout.month')}
            className="rounded border border-line px-2 text-[13px]"
            value={keyMonth || q.data?.keyMonth || ''}
            onChange={(e) => setKeyMonth(e.target.value)}
          />
        }
      />
      <EInvoiceTabs />
      {q.error ? <ProblemAlert error={q.error} onRetry={() => void q.refetch()} /> : null}
      {!q.isLoading && rows.length === 0 ? <EmptyState title={t('tax.tieout.empty')} /> : null}
      <table className="w-full text-[13px]">
        <tbody>
          {rows.map((r) => (
            <tr key={r.feeinvKey} data-testid={`tieout-row-${testIdQualifier(r.providerCode)}`}>
              <td>{r.providerName ?? r.providerCode}</td>
              <td><MoneyCell minor={r.statementsNetMinor} currency="EGP" /></td>
              <td><MoneyCell minor={r.statementsVatMinor} currency="EGP" /></td>
              <td>{r.document?.internalId ?? '—'}</td>
              <td><MoneyCell minor={r.differenceVatMinor ?? 0} currency="EGP" /></td>
              <td><TaxStatus state={r.status} testId={`tieout-status-${testIdQualifier(r.providerCode)}`} /></td>
              <td>
                {r.status === 'CANDIDATE' && r.document ? (
                  <Button size="sm" data-testid={`tieout-confirm-${testIdQualifier(r.providerCode)}`} disabled={confirm.isPending} onClick={() => confirm.mutate({ key: r.feeinvKey, documentId: r.document?.id ?? '' })}>
                    {t('tax.tieout.confirm')}
                  </Button>
                ) : null}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

/** Screen 34: output-document coverage of a period with the "VAT return vs authority documents" comparison. */
export function CoveragePage() {
  const client = useQueryClient()
  const periods = useQuery(periodsQuery)
  const [periodId, setPeriodId] = useState('')
  const effective = periodId || periods.data?.at(-1)?.id || ''
  const q = useQuery(coverageQuery(effective))
  const [open, setOpen] = useState<CoverageFinding | null>(null)
  const [resolution, setResolution] = useState<'EXPLAINED' | 'LINKED'>('EXPLAINED')
  const [reasonCode, setReasonCode] = useState<string>('OTHER')
  const [documentRef, setDocumentRef] = useState('')
  const [note, setNote] = useState('')
  const resolve = useMutation({
    mutationFn: (f: CoverageFinding) =>
      taxApi.resolveFinding({
        periodId: effective,
        findingKey: f.findingKey,
        resolution,
        ...(resolution === 'EXPLAINED' ? { reasonCode } : { documentRef: documentRef.trim() }),
        note,
      }),
    onSuccess: () => {
      setOpen(null)
      setNote('')
      setDocumentRef('')
      void client.invalidateQueries({ queryKey: taxKeys.all })
    },
    onError: (e) => toast.error(toProblemError(e).title),
  })
  const coverage = q.data?.coverage
  return (
    <div>
      <PageHeader
        title={t('tax.coverage.title')}
        description={t('tax.coverage.summary')}
        meta={<span data-testid="coverage-unresolved-count">{coverage?.counts.unresolved ?? 0}</span>}
        actions={
          <select aria-label={t('tax.returns.period')} className="rounded border border-line px-2 text-[13px]" value={effective} onChange={(e) => setPeriodId(e.target.value)}>
            {(periods.data ?? []).map((p) => (
              <option key={p.id} value={p.id}>
                {p.code}
              </option>
            ))}
          </select>
        }
      />
      <EInvoiceTabs />
      {q.error ? <ProblemAlert error={q.error} onRetry={() => void q.refetch()} /> : null}
      {coverage?.comparison ? (
        <dl className="panel mb-4 grid grid-cols-2 gap-1 p-3 text-[13px]" data-testid="coverage-comparison">
          {Object.entries(coverage.comparison).map(([k, v]) => (
            <div key={k} className="contents">
              <dt className="text-ink-3">{k}</dt>
              <dd className="tabular-nums">{String(v ?? '—')}</dd>
            </div>
          ))}
        </dl>
      ) : null}
      <table className="w-full text-[13px]">
        <tbody>
          {(coverage?.findings ?? []).map((f) => (
            <tr key={f.findingKey} data-testid={`coverage-finding-${testIdQualifier(f.type)}-${testIdQualifier(findingId(f))}`}>
              <td>{humanize(f.type ?? '')}</td>
              <td>{findingId(f)}</td>
              <td>{f.resolution ? `${f.resolution}${f.reasonCode ? ` (${f.reasonCode})` : ''}` : ''}</td>
              <td>
                {f.resolution ? null : (
                  <Button size="sm" variant="outline" data-testid={`coverage-resolve-${testIdQualifier(f.type)}-${testIdQualifier(findingId(f))}`} onClick={() => setOpen(f)}>
                    {t('tax.coverage.resolve')}
                  </Button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {open ? (
        <div className="panel mt-4 space-y-2 p-3" role="dialog" aria-label={t('tax.coverage.resolve')}>
          <p className="text-[13px]">
            {open.type} {findingId(open)}
          </p>
          <div className="flex flex-wrap gap-2 text-[13px]">
            <select
              aria-label={t('tax.coverage.resolution')}
              data-testid="coverage-resolve-resolution"
              className="rounded border border-line px-2 py-1"
              value={resolution}
              onChange={(e) => setResolution(e.target.value === 'LINKED' ? 'LINKED' : 'EXPLAINED')}
            >
              <option value="EXPLAINED">{t('tax.coverage.explained')}</option>
              <option value="LINKED">{t('tax.coverage.linked')}</option>
            </select>
            {resolution === 'EXPLAINED' ? (
              <select
                aria-label={t('tax.coverage.reason')}
                data-testid="coverage-resolve-reason"
                className="rounded border border-line px-2 py-1"
                value={reasonCode}
                onChange={(e) => setReasonCode(e.target.value)}
              >
                {COVERAGE_REASONS.map((code) => (
                  <option key={code} value={code}>
                    {t(`tax.coverage.reason.${code}`)}
                  </option>
                ))}
              </select>
            ) : (
              <input
                aria-label={t('tax.coverage.documentRef')}
                placeholder={t('tax.coverage.documentRef')}
                data-testid="coverage-resolve-document"
                className="rounded border border-line px-2 py-1"
                value={documentRef}
                onChange={(e) => setDocumentRef(e.target.value)}
              />
            )}
          </div>
          <textarea
            aria-label={t('tax.coverage.note')}
            placeholder={t('tax.coverage.note')}
            data-testid="coverage-resolve-note"
            className="w-full rounded border border-line p-2 text-[13px]"
            value={note}
            onChange={(e) => setNote(e.target.value)}
          />
          <Button
            size="sm"
            data-testid="coverage-resolve-submit"
            disabled={(resolution === 'EXPLAINED' ? note.trim().length < 5 : documentRef.trim() === '') || resolve.isPending}
            onClick={() => resolve.mutate(open)}
          >
            {t('tax.coverage.save')}
          </Button>
        </div>
      ) : null}
    </div>
  )
}

/** R2c screen: KSA UBL upload and QR check, with the evidence list. */
export function KsaEvidencePage() {
  const client = useQueryClient()
  const list = useQuery(einvoicesQuery({ countryPack: 'KSA' }))
  const bills = useQuery(ksaBillsQuery)
  const [result, setResult] = useState<EvidenceResult | null>(null)
  const [billId, setBillId] = useState('')
  const [qrText, setQrText] = useState('')
  const done = (r: EvidenceResult) => {
    setResult(r)
    void client.invalidateQueries({ queryKey: taxKeys.all })
  }
  const upload = useMutation({ mutationFn: (file: File) => taxApi.uploadUbl(file), onSuccess: done, onError: (e) => toast.error(toProblemError(e).title) })
  const qr = useMutation({ mutationFn: () => taxApi.checkQr(billId.trim(), qrText.trim()), onSuccess: done, onError: (e) => toast.error(toProblemError(e).title) })
  const checks = (result?.checks ?? []) as { code: string; outcome: string }[]
  return (
    <div>
      <PageHeader title={t('tax.ksa.title')} description={t('tax.ksa.summary')} />
      <EInvoiceTabs />
      <div className="mb-4 grid gap-4 md:grid-cols-2">
        <label className="panel block p-3 text-[13px]">
          {t('tax.ksa.upload')}
          <input
            type="file"
            accept=".xml,application/xml,text/xml"
            data-testid="tax-ksa-upload"
            className="mt-2 block"
            onChange={(e) => {
              const file = e.target.files?.[0]
              if (file) upload.mutate(file)
            }}
          />
        </label>
        <div className="panel space-y-2 p-3 text-[13px]">
          <select aria-label={t('tax.ksa.bill')} data-testid="tax-ksa-qr-bill" className="w-full rounded border border-line px-2 py-1" value={billId} onChange={(e) => setBillId(e.target.value)}>
            <option value="">{t('tax.ksa.bill')}</option>
            {(bills.data ?? []).map((bill) => (
              <option key={bill.id} value={bill.id}>
                {[bill.vendorInvoiceNumber, bill.partyName].filter(Boolean).join(' - ') || bill.id}
              </option>
            ))}
          </select>
          <textarea aria-label={t('tax.ksa.qr')} placeholder={t('tax.ksa.qr')} data-testid="tax-ksa-qr-text" className="w-full rounded border border-line p-2" value={qrText} onChange={(e) => setQrText(e.target.value)} />
          <Button size="sm" data-testid="tax-ksa-qr-submit" disabled={billId.trim() === '' || qrText.trim() === '' || qr.isPending} onClick={() => qr.mutate()}>
            {t('tax.ksa.check')}
          </Button>
        </div>
      </div>
      {result ? (
        <div className="panel mb-4 p-3 text-[13px]">
          <TaxStatus state={result.evidenceStatus} testId="tax-ksa-status" />
          {result.duplicateOf ? <span className="ms-2 text-ink-3">{t('tax.ksa.duplicate')}</span> : null}
          <ul className="mt-2">
            {checks.map((c) => (
              <li key={c.code} data-testid={`tax-ksa-check-${c.code}`} data-state={c.outcome}>
                {c.code}: {c.outcome}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
      {list.error ? <ProblemAlert error={list.error} /> : null}
      <table className="w-full text-[13px]" data-testid="tax-ksa-list">
        <tbody>
          {(list.data?.items ?? []).map((d) => (
            <tr key={d.id} data-testid={`tax-ksa-row-${d.internalId}`}>
              <td>{d.internalId}</td>
              <td>{d.issuerName}</td>
              <td>{d.sourceFormat}</td>
              <td><MoneyCell minor={d.vatMinor ?? 0} currency={d.currency ?? 'SAR'} /></td>
              <td><TaxStatus state={d.evidenceStatus} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
