import { useMutation, useQueryClient } from '@tanstack/react-query'
import { type FormEvent, useId, useMemo, useRef, useState } from 'react'
import { toast } from 'sonner'
import { CodeId } from '@/components/kit/CodeId'
import { Drawer } from '@/components/kit/Drawer'
import { Money } from '@/components/kit/Money'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Spinner } from '@/components/ui/spinner'
import { Textarea } from '@/components/ui/textarea'
import { formatMoney, t } from '@/i18n'
import { newIdempotencyKey, ProblemError } from '@/lib/api'
import { parseMoneyToMinor } from '@/lib/money'
import { cn } from '@/lib/utils'
import { type ClaimDto, disputesApi, disputesKeys, type RecordRecoveryRequest, type RecoveryKind } from './api'
import { outstandingLines, outstandingTotal, planAllocation } from './recovery'
import { recoveryKindsFor } from './statuses'

const DOCUMENT_NUMBER = /^[A-Za-z0-9][A-Za-z0-9._/-]{0,63}$/

const SELECT_CLASS =
  'h-8 w-full rounded-lg border border-input bg-transparent px-2 text-sm outline-none focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50'

function isClaim(value: unknown, id: string | undefined): value is ClaimDto {
  return Boolean(value && typeof value === 'object' && (value as ClaimDto).id === id && Array.isArray((value as ClaimDto).lines))
}

/**
 * Records a recovery against a claim (docs/spec/disputes.md 9.7): a credit note, statement adjustment or bank transfer
 * once the courier has answered, or a lump sum (split in proportion, approved by a checker) from submission on.
 * The preview mirrors the server: an amount equal to the outstanding accepted total allocates itself line by line;
 * any other amount is split by hand. One Idempotency-Key per distinct request, kept across retries.
 */
export function RecoveryDrawer({ claim, businessDate, onClose }: { claim: ClaimDto; businessDate: string | undefined; onClose: () => void }) {
  const queryClient = useQueryClient()
  const formId = useId()
  const kinds = recoveryKindsFor(claim.state)
  const currency = claim.currency ?? 'EGP'
  const lines = useMemo(() => outstandingLines(claim), [claim])
  const outstanding = outstandingTotal(lines)

  const [kind, setKind] = useState<RecoveryKind>(kinds[0] ?? 'CREDIT_NOTE')
  const [documentNumber, setDocumentNumber] = useState('')
  const [documentDate, setDocumentDate] = useState(businessDate ?? '')
  const [net, setNet] = useState('')
  const [vat, setVat] = useState('')
  const [note, setNote] = useState('')
  const [manual, setManual] = useState<Record<string, string>>({})
  const [invalid, setInvalid] = useState<ProblemError | null>(null)
  const sent = useRef<{ fingerprint: string; key: string } | null>(null)

  const netMinor = net.trim() ? parseMoneyToMinor(net, currency) : null
  const vatMinor = vat.trim() ? parseMoneyToMinor(vat, currency) : 0
  const amountMinor = netMinor !== null && vatMinor !== null ? netMinor + vatMinor : null
  const manualMinor = useMemo(() => {
    const out: Record<string, number | null> = {}
    for (const [exceptionId, text] of Object.entries(manual)) out[exceptionId] = text.trim() ? parseMoneyToMinor(text, currency) : null
    return out
  }, [manual, currency])
  const plan = planAllocation(lines, amountMinor, kind, manualMinor)

  const record = useMutation({
    mutationFn: ({ request, key }: { request: RecordRecoveryRequest; key: string }) =>
      disputesApi.recordRecovery(claim.id ?? '', claim.version ?? 0, request, key),
    meta: { silentError: true },
    onSuccess: async (result) => {
      if (isClaim(result, claim.id)) queryClient.setQueryData(disputesKeys.claim(claim.id ?? ''), result)
      toast.success(kind === 'LUMP_SUM' ? t('disputes.recovery.lumpSumProposed') : t('disputes.recovery.recorded'))
      await queryClient.invalidateQueries({ queryKey: disputesKeys.all })
      onClose()
    },
  })

  const fail = (title: string) => {
    setInvalid(new ProblemError({ status: 422, title }))
  }

  const submit = (event: FormEvent) => {
    event.preventDefault()
    setInvalid(null)
    const number = documentNumber.trim()
    if (!DOCUMENT_NUMBER.test(number)) return fail(t('disputes.recovery.error.documentNumber'))
    if (!documentDate) return fail(t('disputes.recovery.error.documentDate'))
    if (netMinor === null || netMinor <= 0) return fail(t('disputes.recovery.error.net'))
    if (vatMinor === null || vatMinor < 0) return fail(t('disputes.recovery.error.vat'))
    if (plan.mode === 'manual' && !plan.valid) return fail(t('disputes.recovery.error.allocation'))
    const request: RecordRecoveryRequest = {
      kind,
      documentNumber: number,
      documentDate,
      netMinor,
      vatMinor,
      amountMinor: netMinor + vatMinor,
      currency,
      allocations: plan.mode === 'manual' ? plan.allocations : undefined,
      note: note.trim() || undefined,
    }
    const fingerprint = JSON.stringify(request)
    if (sent.current?.fingerprint !== fingerprint) sent.current = { fingerprint, key: newIdempotencyKey() }
    record.mutate({ request, key: sent.current.key })
  }

  const field = (name: string) => `${formId}-${name}`

  return (
    <Drawer
      open
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      size="lg"
      eyebrow={claim.number}
      title={t('disputes.recovery.title')}
      description={t('disputes.recovery.description', { outstanding: formatMoney(outstanding, currency) })}
      data-testid="claim-recovery-drawer"
      footer={
        <>
          <Button type="button" variant="ghost" onClick={onClose} disabled={record.isPending}>
            {t('common.cancel')}
          </Button>
          <Button type="submit" form={formId} data-testid="claim-recovery-submit" disabled={record.isPending} aria-busy={record.isPending || undefined}>
            {record.isPending ? <Spinner className="size-3.5" /> : null}
            {kind === 'LUMP_SUM' ? t('disputes.recovery.submitLumpSum') : t('disputes.recovery.submit')}
          </Button>
        </>
      }
    >
      <form id={formId} onSubmit={submit} noValidate className="grid gap-4">
        <div className="grid gap-4 sm:grid-cols-2">
          <div className="grid gap-1.5">
            <Label htmlFor={field('kind')}>{t('disputes.recovery.kind')}</Label>
            <select
              id={field('kind')}
              data-testid="claim-recovery-kind"
              className={SELECT_CLASS}
              value={kind}
              onChange={(event) => setKind(event.target.value as RecoveryKind)}
            >
              {kinds.map((option) => (
                <option key={option} value={option}>
                  {t(`disputes.recoveryKind.${option}`)}
                </option>
              ))}
            </select>
          </div>
          <div className="grid gap-1.5">
            <Label htmlFor={field('number')}>{t('disputes.recovery.documentNumber')}</Label>
            <Input
              id={field('number')}
              data-testid="claim-recovery-number"
              value={documentNumber}
              autoComplete="off"
              spellCheck={false}
              className="font-mono"
              onChange={(event) => setDocumentNumber(event.target.value)}
            />
          </div>
          <div className="grid gap-1.5">
            <Label htmlFor={field('date')}>{t('disputes.recovery.documentDate')}</Label>
            <Input
              id={field('date')}
              type="date"
              data-testid="claim-recovery-date"
              value={documentDate}
              max={businessDate}
              onChange={(event) => setDocumentDate(event.target.value)}
            />
          </div>
          <div aria-hidden className="hidden sm:block" />
          <div className="grid gap-1.5">
            <Label htmlFor={field('net')}>{t('disputes.recovery.net', { currency })}</Label>
            <Input
              id={field('net')}
              data-testid="claim-recovery-net"
              inputMode="decimal"
              autoComplete="off"
              className="text-end tabular-nums"
              value={net}
              aria-invalid={net.trim() !== '' && netMinor === null ? true : undefined}
              onChange={(event) => setNet(event.target.value)}
            />
          </div>
          <div className="grid gap-1.5">
            <Label htmlFor={field('vat')}>{t('disputes.recovery.vat', { currency })}</Label>
            <Input
              id={field('vat')}
              data-testid="claim-recovery-vat"
              inputMode="decimal"
              autoComplete="off"
              placeholder="0.00"
              className="text-end tabular-nums"
              value={vat}
              aria-invalid={vatMinor === null ? true : undefined}
              onChange={(event) => setVat(event.target.value)}
            />
          </div>
        </div>
        <p className="flex items-baseline justify-between border-t border-line pt-3 text-[13px]">
          <span className="text-ink-2">{t('disputes.recovery.total')}</span>
          {amountMinor !== null ? (
            <Money minor={amountMinor} currency={currency} strong data-testid="claim-recovery-total" />
          ) : (
            <span className="text-ink-3">{t('disputes.recovery.totalPending')}</span>
          )}
        </p>

        <section aria-labelledby={field('preview')} className="grid gap-2" data-testid="claim-recovery-preview" data-mode={plan.mode}>
          <h3 id={field('preview')} className="eyebrow">
            {t('disputes.recovery.preview')}
          </h3>
          {plan.mode === 'empty' ? <p className="text-[13px] text-ink-3">{t('disputes.recovery.previewEmpty')}</p> : null}
          {plan.mode === 'lumpSum' ? <p className="text-[13px] text-ink-2">{t('disputes.recovery.previewLumpSum')}</p> : null}
          {plan.mode === 'auto' ? <p className="text-[13px] text-ink-2">{t('disputes.recovery.previewAuto')}</p> : null}
          {plan.mode === 'manual' ? (
            <p className={cn('text-[13px]', plan.valid ? 'text-ink-2' : 'text-caution')} role="status">
              {t('disputes.recovery.previewManual', {
                allocated: formatMoney(plan.allocatedMinor, currency),
                remaining: formatMoney(plan.remainingMinor, currency),
              })}
            </p>
          ) : null}
          {lines.length === 0 && plan.mode !== 'lumpSum' ? (
            <p className="text-[13px] text-ink-3">{t('disputes.recovery.nothingOutstanding')}</p>
          ) : null}
          {lines.length > 0 && plan.mode !== 'lumpSum' ? (
            <table className="w-full text-[13px]">
              <caption className="sr-only">{t('disputes.recovery.preview')}</caption>
              <thead>
                <tr className="text-xs text-ink-3">
                  <th scope="col" className="py-1 text-start font-medium">
                    {t('disputes.claim.col.awb')}
                  </th>
                  <th scope="col" className="py-1 text-end font-medium">
                    {t('disputes.recovery.outstanding')}
                  </th>
                  <th scope="col" className="py-1 text-end font-medium">
                    {t('disputes.recovery.allocation')}
                  </th>
                </tr>
              </thead>
              <tbody>
                {lines.map((item) => {
                  const share = plan.mode === 'auto' ? item.outstandingMinor : (manualMinor[item.exceptionId] ?? null)
                  const over = plan.mode === 'manual' && plan.overLines.includes(item.exceptionId)
                  return (
                    <tr key={item.exceptionId} className="border-t border-line" data-testid={`claim-recovery-line-${item.exceptionId}`}>
                      <td className="py-1.5">
                        <CodeId value={item.line.awb ?? item.exceptionId} />
                      </td>
                      <td className="py-1.5 text-end">
                        <Money minor={item.outstandingMinor} currency={currency} />
                      </td>
                      <td className="py-1.5 text-end">
                        {plan.mode === 'manual' ? (
                          <Input
                            aria-label={t('disputes.recovery.allocationFor', { awb: item.line.awb ?? item.exceptionId })}
                            data-testid={`claim-recovery-allocation-${item.exceptionId}`}
                            inputMode="decimal"
                            className="ms-auto h-7 w-32 text-end tabular-nums"
                            value={manual[item.exceptionId] ?? ''}
                            aria-invalid={over || undefined}
                            onChange={(event) => setManual((current) => ({ ...current, [item.exceptionId]: event.target.value }))}
                          />
                        ) : share !== null ? (
                          <Money minor={share} currency={currency} data-testid={`claim-recovery-share-${item.exceptionId}`} />
                        ) : (
                          <span className="text-ink-3">{t('disputes.recovery.noShare')}</span>
                        )}
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          ) : null}
        </section>

        <div className="grid gap-1.5">
          <Label htmlFor={field('note')}>{t('disputes.recovery.note')}</Label>
          <Textarea id={field('note')} value={note} maxLength={500} onChange={(event) => setNote(event.target.value)} />
        </div>
        {invalid ? <ProblemAlert error={invalid} /> : null}
        {record.error ? <ProblemAlert error={record.error} /> : null}
      </form>
    </Drawer>
  )
}
