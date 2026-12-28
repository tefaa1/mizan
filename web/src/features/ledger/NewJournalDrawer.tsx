import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { Plus, Trash2 } from 'lucide-react'
import { type FormEvent, useMemo, useState } from 'react'
import { Drawer } from '@/components/kit/Drawer'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { accountsQuery, ledgerKeys, type ManualJournalRequest, type ManualJournalSubmission, toMinor } from '@/features/ledger/api'
import { NativeSelect } from '@/features/ledger/controls'
import { t } from '@/i18n'
import { api, newIdempotencyKey } from '@/lib/api'
import { flattenPages } from '@/lib/query'

type Row = { accountId: string; debit: string; credit: string }
const EMPTY: Row = { accountId: '', debit: '', credit: '' }

/** r2b L1 (screen 18, drawer "New journal"): every manual journal is an ADJUSTMENT journal behind a MANUAL_JOURNAL approval. */
export function NewJournalDrawer({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  const queryClient = useQueryClient()
  const accounts = useInfiniteQuery({ ...accountsQuery, enabled: open })
  const postable = useMemo(() => flattenPages(accounts.data).filter((a) => a.postable && a.active && !a.control), [accounts.data])
  const [date, setDate] = useState('')
  const [description, setDescription] = useState('')
  const [rows, setRows] = useState<Row[]>([{ ...EMPTY }, { ...EMPTY }])
  const [key] = useState(newIdempotencyKey)
  const submit = useMutation({
    mutationFn: (body: ManualJournalRequest) => api.post<ManualJournalSubmission>('/api/journals', body, { idempotencyKey: key }),
    meta: { silentError: true },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ledgerKeys.all })
      onOpenChange(false)
    },
  })
  const debit = rows.reduce((sum, r) => sum + toMinor(r.debit), 0)
  const credit = rows.reduce((sum, r) => sum + toMinor(r.credit), 0)
  const balanced = debit > 0 && debit === credit
  const set = (index: number, patch: Partial<Row>) => setRows((current) => current.map((r, i) => (i === index ? { ...r, ...patch } : r)))

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    submit.mutate({
      documentDate: date,
      description,
      lines: rows
        .filter((r) => r.accountId && (toMinor(r.debit) > 0 || toMinor(r.credit) > 0))
        .map((r) => ({ accountId: r.accountId, side: toMinor(r.debit) > 0 ? 'DEBIT' : 'CREDIT', amountMinor: toMinor(r.debit) || toMinor(r.credit) })),
    })
  }

  return (
    <Drawer open={open} onOpenChange={onOpenChange} title={t('ledger.journalForm.title')} description={t('ledger.journalForm.summary')} size="lg" data-testid="journal-form">
      <form className="space-y-3" onSubmit={onSubmit}>
        <div className="grid grid-cols-2 gap-3">
          <div className="space-y-1">
            <Label htmlFor="jf-date">{t('ledger.journalForm.date')}</Label>
            <Input id="jf-date" type="date" required value={date} onChange={(e) => setDate(e.target.value)} data-testid="journal-form-date" />
          </div>
          <div className="space-y-1">
            <Label htmlFor="jf-description">{t('ledger.journalForm.description')}</Label>
            <Input id="jf-description" required minLength={5} maxLength={200} value={description} onChange={(e) => setDescription(e.target.value)} data-testid="journal-form-description" />
          </div>
        </div>
        <table className="w-full text-sm">
          <thead>
            <tr className="text-start text-xs text-ink-muted">
              <th className="text-start">{t('ledger.journalForm.account')}</th>
              <th className="text-end">{t('ledger.journalForm.debit')}</th>
              <th className="text-end">{t('ledger.journalForm.credit')}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {rows.map((row, index) => {
              const n = index + 1
              return (
                <tr key={n}>
                  <td>
                    <NativeSelect aria-label={t('ledger.journalForm.account')} value={row.accountId} onChange={(e) => set(index, { accountId: e.target.value })} data-testid={`journal-form-line-${n}-account`}>
                      <option value="">—</option>
                      {postable.map((a) => (
                        <option key={a.id} value={a.id}>
                          {a.code} {a.nameEn}
                        </option>
                      ))}
                    </NativeSelect>
                  </td>
                  <td>
                    <Input inputMode="decimal" aria-label={t('ledger.journalForm.debit')} className="text-end tabular-nums" value={row.debit} onChange={(e) => set(index, { debit: e.target.value, credit: '' })} data-testid={`journal-form-line-${n}-debit`} />
                  </td>
                  <td>
                    <Input inputMode="decimal" aria-label={t('ledger.journalForm.credit')} className="text-end tabular-nums" value={row.credit} onChange={(e) => set(index, { credit: e.target.value, debit: '' })} data-testid={`journal-form-line-${n}-credit`} />
                  </td>
                  <td>
                    {rows.length > 2 ? (
                      <Button type="button" variant="ghost" size="icon" aria-label={t('ledger.journalForm.removeLine')} onClick={() => setRows((current) => current.filter((_, i) => i !== index))}>
                        <Trash2 aria-hidden />
                      </Button>
                    ) : null}
                  </td>
                </tr>
              )
            })}
          </tbody>
        </table>
        <div className="flex items-center justify-between">
          <Button type="button" variant="outline" size="sm" onClick={() => setRows((current) => [...current, { ...EMPTY }])} data-testid="journal-form-add-line">
            <Plus aria-hidden /> {t('ledger.journalForm.addLine')}
          </Button>
          <span className="text-xs" data-testid="journal-form-balance" data-state={balanced ? 'BALANCED' : 'UNBALANCED'}>
            {balanced ? t('ledger.journalForm.balanced') : t('ledger.journalForm.unbalanced')}
          </span>
        </div>
        {submit.error ? (
          <div data-testid="journal-form-problem">
            <ProblemAlert error={submit.error} />
          </div>
        ) : null}
        <Button type="submit" disabled={!balanced || submit.isPending} data-testid="journal-form-submit">
          {t('ledger.journalForm.submit')}
        </Button>
      </form>
    </Drawer>
  )
}
