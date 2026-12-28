import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Repeat } from 'lucide-react'
import { type FormEvent, useState } from 'react'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { useSession } from '@/features/auth/session'
import { closeApi, closeKeys, type RecurringJournal, recurringQuery } from '@/features/close/api'
import { RECURRING_STATE } from '@/features/close/statuses'
import { t } from '@/i18n'

/** Screen 35: recurring journal templates (C5-C7). Creating is maker work; activating needs a second person. */
export function RecurringJournalsPage() {
  const session = useSession()
  const queryClient = useQueryClient()
  const list = useQuery(recurringQuery())
  const [open, setOpen] = useState(false)
  const move = useMutation({
    mutationFn: ({ journal, to }: { journal: RecurringJournal; to: 'ACTIVE' | 'RETIRED' }) => closeApi.moveRecurring(journal, to),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: closeKeys.recurring }),
  })
  const columns: DataTableColumn<RecurringJournal>[] = [
    { id: 'code', header: t('close.recurring.col.code'), width: 200, cell: (j) => <span className="code-id">{`${j.code} r${j.revision}`}</span> },
    { id: 'name', header: t('close.recurring.col.name'), minWidth: 200, cell: (j) => j.nameEn },
    { id: 'kind', header: t('close.recurring.col.kind'), width: 110, cell: (j) => j.kind },
    { id: 'day', header: t('close.recurring.col.day'), width: 60, cell: (j) => j.dayOfPeriod },
    { id: 'total', header: t('close.recurring.col.total'), numeric: true, width: 150, cell: (j) => <MoneyCell minor={j.totalMinor ?? 0} currency={j.currency ?? 'EGP'} /> },
    { id: 'from', header: t('close.recurring.col.from'), width: 120, cell: (j) => (j.effectiveFrom ? <BusinessDate value={j.effectiveFrom} /> : null) },
    { id: 'state', header: t('close.recurring.col.state'), width: 110, cell: (j) => <StatusChip {...statusChipProps(RECURRING_STATE, j.state)} /> },
    {
      id: 'actions',
      header: '',
      width: 180,
      cell: (j) =>
        session.can('journals:approve') ? (
          <span className="flex gap-1">
            {j.state === 'DRAFT' && j.createdBy !== session.me.user.id ? (
              <Button size="xs" variant="outline" onClick={() => move.mutate({ journal: j, to: 'ACTIVE' })} data-testid={`recurring-activate-${j.code}`}>
                {t('close.recurring.activate')}
              </Button>
            ) : null}
            {j.state !== 'RETIRED' ? (
              <Button size="xs" variant="ghost" onClick={() => move.mutate({ journal: j, to: 'RETIRED' })} data-testid={`recurring-retire-${j.code}`}>
                {t('close.recurring.retire')}
              </Button>
            ) : null}
          </span>
        ) : null,
    },
  ]
  return (
    <div>
      <PageHeader
        eyebrow={t('close.eyebrow')}
        title={t('close.recurring.title')}
        description={t('close.recurring.summary')}
        actions={
          session.can('journals:create') ? (
            <Button onClick={() => setOpen(true)} data-testid="recurring-new">
              {t('close.recurring.new')}
            </Button>
          ) : null
        }
      />
      {move.error ? <ProblemAlert error={move.error} className="mb-3" /> : null}
      <DataTable
        data-testid="recurring-table"
        label={t('close.recurring.title')}
        columns={columns}
        rows={list.data?.items ?? []}
        getRowId={(j) => j.id ?? ''}
        rowTestId={(j) => `recurring-row-${j.code}-${j.revision}`}
        loading={list.isPending}
        error={list.error}
        onRetry={() => void list.refetch()}
        empty={{ icon: Repeat, title: t('close.recurring.empty') }}
      />
      <NewRecurringDrawer open={open} onOpenChange={setOpen} />
    </div>
  )
}

function NewRecurringDrawer({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  const queryClient = useQueryClient()
  const [form, setForm] = useState({ code: '', nameEn: '', nameAr: '', kind: 'RECURRING', currency: 'EGP', dayOfPeriod: '1', autoReverse: false, effectiveFrom: '', debit: '', credit: '', amount: '' })
  const create = useMutation({
    mutationFn: () =>
      closeApi.createRecurring({
        code: form.code,
        nameEn: form.nameEn,
        nameAr: form.nameAr,
        kind: form.kind,
        currency: form.currency,
        dayOfPeriod: Number(form.dayOfPeriod),
        autoReverse: form.autoReverse,
        effectiveFrom: form.effectiveFrom,
        lines: [
          { accountId: form.debit, side: 'DEBIT', amountMinor: Number(form.amount) },
          { accountId: form.credit, side: 'CREDIT', amountMinor: Number(form.amount) },
        ],
      }),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: closeKeys.recurring })
      onOpenChange(false)
    },
  })
  const field = (key: keyof typeof form, label: string, type = 'text') => (
    <label className="flex flex-col gap-1 text-xs">
      {label}
      <input
        className="rounded border border-line-strong bg-surface px-2 py-1 text-[13px]"
        type={type}
        value={String(form[key])}
        onChange={(event) => setForm({ ...form, [key]: event.target.value })}
        data-testid={`recurring-form-${key}`}
      />
    </label>
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    create.mutate()
  }
  return (
    <Drawer open={open} onOpenChange={onOpenChange} title={t('close.recurring.new')} data-testid="recurring-drawer">
      <form className="flex flex-col gap-2" onSubmit={submit}>
        {field('code', t('close.form.code'))}
        {field('nameEn', t('close.form.nameEn'))}
        {field('nameAr', t('close.form.nameAr'))}
        <label className="flex flex-col gap-1 text-xs">
          {t('close.form.kind')}
          <select className="rounded border border-line-strong bg-surface px-2 py-1" value={form.kind} onChange={(event) => setForm({ ...form, kind: event.target.value })} data-testid="recurring-form-kind">
            <option value="RECURRING">RECURRING</option>
            <option value="ACCRUAL">ACCRUAL</option>
            <option value="DEPRECIATION">DEPRECIATION</option>
          </select>
        </label>
        {field('currency', t('close.form.currency'))}
        {field('dayOfPeriod', t('close.form.day'), 'number')}
        {field('effectiveFrom', t('close.form.effectiveFrom'), 'date')}
        {field('debit', t('close.form.debitAccount'))}
        {field('credit', t('close.form.creditAccount'))}
        {field('amount', t('close.form.amount'), 'number')}
        <label className="flex items-center gap-2 text-xs">
          <input type="checkbox" checked={form.autoReverse} onChange={(event) => setForm({ ...form, autoReverse: event.target.checked })} data-testid="recurring-form-autoReverse" />
          {t('close.form.autoReverse')}
        </label>
        {create.error ? <ProblemAlert error={create.error} /> : null}
        <Button type="submit" disabled={create.isPending} data-testid="recurring-form-submit">
          {t('close.form.submit')}
        </Button>
      </form>
    </Drawer>
  )
}
