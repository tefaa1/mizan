import { useQuery } from '@tanstack/react-query'
import { ArrowLeft, ExternalLink, History } from 'lucide-react'
import { Link, useParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { KeyValue, type KeyValueItem } from '@/components/kit/KeyValue'
import { Money, MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { auditTrailPath } from '@/features/audit/api'
import { glDetailPath, type Journal, type JournalLine, journalQuery, moduleLabel, sourcePath, sumColumn } from '@/features/ledger/api'
import { JournalNumber, LateChip } from '@/features/ledger/parts'
import { BALANCE_STATUS, JOURNAL_KIND_STATUS, NUMBERING_STATUS } from '@/features/ledger/statuses'
import { t } from '@/i18n'
import { formatDateTime } from '@/lib/format'

function journalLink(id: string) {
  return `/app/journals/${encodeURIComponent(id)}`
}

/** Screen 18 (detail): one journal with its postings, open-item keys, source, numbering state and late flag. */
export function JournalPage() {
  const { id = '' } = useParams()
  const journal = useQuery({ ...journalQuery(id), enabled: id !== '' })
  const data = journal.data

  return (
    <div className="space-y-5">
      <div>
        <Button asChild variant="ghost" size="sm" className="-ms-2 mb-1">
          <Link to="/app/journals">
            <ArrowLeft aria-hidden className="rtl:rotate-180" />
            {t('ledger.journal.back')}
          </Link>
        </Button>
        <PageHeader
          eyebrow={t('ledger.eyebrow')}
          title={data?.number ? t('ledger.journal.titleNumber', { number: data.number }) : t('ledger.journal.title')}
          description={data?.description ? <BidiText>{data.description}</BidiText> : t('ledger.journal.summary')}
          meta={
            data ? (
              <span className="flex flex-wrap items-center gap-1.5">
                <StatusChip {...statusChipProps(JOURNAL_KIND_STATUS, data.kind)} data-testid="journal-kind" />
                <StatusChip {...statusChipProps(NUMBERING_STATUS, data.number ? 'NUMBERED' : 'PENDING')} data-testid="journal-numbering" />
                {data.late ? <LateChip /> : null}
              </span>
            ) : null
          }
        />
      </div>
      {journal.isPending ? (
        <Skeleton className="h-48 w-full" />
      ) : journal.error ? (
        <ProblemAlert error={journal.error} onRetry={() => void journal.refetch()} />
      ) : data ? (
        <JournalBody journal={data} />
      ) : null}
    </div>
  )
}

function JournalBody({ journal }: { journal: Journal }) {
  const lines = journal.lines ?? []
  const currency = lines[0]?.functionalCurrency ?? journal.currency ?? 'EGP'
  const debit = sumColumn(lines, (line) => line.debitMinor)
  const credit = sumColumn(lines, (line) => line.creditMinor)
  const source = sourcePath(journal.sourceModule, journal.sourceType, journal.sourceId)

  const facts: KeyValueItem[] = [
    { label: t('ledger.journal.number'), value: <JournalNumber number={journal.number} />, hint: journal.numberedAt ? formatDateTime(journal.numberedAt) : t('ledger.journals.unnumberedHint') },
    { label: t('ledger.journal.documentDate'), value: journal.documentDate ? <BusinessDate value={journal.documentDate} /> : '—' },
    {
      label: t('ledger.journal.period'),
      value: <span className="code-id">{journal.periodCode}</span>,
      hint: journal.late && journal.originalPeriodCode ? t('ledger.journal.originalPeriod', { code: journal.originalPeriodCode }) : undefined,
    },
    {
      label: t('ledger.journal.source'),
      value: (
        <span className="inline-flex flex-wrap items-center justify-end gap-2" data-testid="journal-source">
          <span>
            {moduleLabel(journal.sourceModule)} · {journal.sourceType}
          </span>
          {source ? (
            <Link to={source} className="inline-flex items-center gap-1 text-money underline-offset-2 hover:underline" data-testid="journal-source-link">
              {t('ledger.journal.openSource')}
              <ExternalLink aria-hidden className="size-3.5" />
            </Link>
          ) : null}
          {journal.sourceType && journal.sourceId ? (
            <Link to={auditTrailPath(journal.sourceType, journal.sourceId)} className="inline-flex items-center gap-1 text-ink-2 underline-offset-2 hover:underline">
              <History aria-hidden className="size-3.5" />
              {t('ledger.journal.sourceHistory')}
            </Link>
          ) : null}
        </span>
      ),
      hint: journal.sourceId ? <CodeId value={journal.sourceId} copyable /> : undefined,
    },
    {
      label: t('ledger.journal.event'),
      value: journal.businessEventKey ? <CodeId value={journal.businessEventKey} copyable /> : '—',
      hint: journal.businessEventId ? (
        <Link to={`/app/journals?businessEventId=${encodeURIComponent(journal.businessEventId)}`} className="underline-offset-2 hover:underline" data-testid="journal-event-journals">
          {t('ledger.journal.eventJournals')}
        </Link>
      ) : undefined,
    },
    { label: t('ledger.journal.generation'), value: journal.generation ?? 1, numeric: true },
  ]
  if (journal.rulesetCode) {
    facts.push({
      label: t('ledger.journal.ruleset'),
      value: (
        <Link to={`/app/posting-rules${journal.rulesetId ? `?ruleset=${encodeURIComponent(journal.rulesetId)}` : ''}`} className="underline-offset-2 hover:underline" data-testid="journal-ruleset">
          {t('ledger.journal.rulesetValue', { code: journal.rulesetCode, version: journal.rulesetVersion ?? 1, rule: journal.ruleId ?? '' })}
        </Link>
      ),
    })
  }
  if (journal.reversesJournalId) {
    facts.push({ label: t('ledger.journal.reverses'), value: <Link to={journalLink(journal.reversesJournalId)} data-testid="journal-reverses" className="underline-offset-2 hover:underline">{t('ledger.journal.title')}</Link> })
  }
  if (journal.reversedByJournalId) {
    facts.push({ label: t('ledger.journal.reversedBy'), value: <Link to={journalLink(journal.reversedByJournalId)} data-testid="journal-reversed-by" className="underline-offset-2 hover:underline">{t('ledger.journal.title')}</Link> })
  }
  if (journal.createdAt) facts.push({ label: t('ledger.journal.posted'), value: formatDateTime(journal.createdAt) })

  const columns: DataTableColumn<JournalLine>[] = [
    { id: 'line', header: t('ledger.journal.col.line'), width: 48, numeric: true, cell: (line) => line.lineNo },
    {
      id: 'account',
      header: t('ledger.journal.col.account'),
      minWidth: 240,
      cell: (line) => (
        <span className="flex min-w-0 items-baseline gap-2">
          {line.accountId ? (
            <Link to={glDetailPath(line.accountId, { from: journal.documentDate, to: journal.documentDate })} className="code-id shrink-0 underline-offset-2 hover:underline">
              {line.accountCode}
            </Link>
          ) : (
            <span className="code-id shrink-0">{line.accountCode}</span>
          )}
          <BidiText className="truncate">{line.accountNameEn}</BidiText>
          {line.accountNameAr ? (
            <span lang="ar" dir="auto" className="truncate font-arabic text-ink-3">
              {line.accountNameAr}
            </span>
          ) : null}
        </span>
      ),
    },
    {
      id: 'openItem',
      header: t('ledger.journal.col.openItem'),
      width: 240,
      cell: (line) =>
        line.openItemKey ? (
          line.accountId ? (
            <Link
              to={glDetailPath(line.accountId, { openItemKey: line.openItemKey })}
              aria-label={t('ledger.journal.openItemDetail', { key: line.openItemKey })}
              className="block truncate underline-offset-2 hover:underline"
              data-testid={`journal-open-item-${line.lineNo}`}
            >
              <CodeId value={line.openItemKey} />
            </Link>
          ) : (
            <CodeId value={line.openItemKey} />
          )
        ) : (
          <span className="text-ink-3">{'—'}</span>
        ),
    },
    { id: 'memo', header: t('ledger.journal.col.memo'), minWidth: 160, cell: (line) => <BidiText className="block truncate text-ink-2">{line.memo}</BidiText> },
    { id: 'tax', header: t('ledger.journal.col.tax'), width: 120, cell: (line) => (line.taxCode ? <span className="code-id text-ink-2">{line.taxCode}</span> : null) },
    {
      id: 'debit',
      header: t('ledger.journal.col.debit'),
      numeric: true,
      width: 140,
      cell: (line) => (line.debitMinor ? <MoneyCell minor={line.debitMinor} currency={line.functionalCurrency ?? currency} showCurrency={false} data-testid={`journal-debit-${line.lineNo}`} /> : null),
    },
    {
      id: 'credit',
      header: t('ledger.journal.col.credit'),
      numeric: true,
      width: 140,
      cell: (line) => (line.creditMinor ? <MoneyCell minor={line.creditMinor} currency={line.functionalCurrency ?? currency} showCurrency={false} data-testid={`journal-credit-${line.lineNo}`} /> : null),
    },
  ]

  return (
    <>
      <section className="panel p-4" aria-label={t('ledger.journal.facts')}>
        <KeyValue items={facts} columns={3} />
      </section>
      <section className="space-y-2">
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-sm font-semibold">{t('ledger.journal.lines')}</h2>
          <StatusChip {...statusChipProps(BALANCE_STATUS, debit === credit ? 'BALANCED' : 'UNBALANCED')} label={debit === credit ? t('ledger.journal.balanced') : t('ledger.journal.unbalanced')} data-testid="journal-balanced" />
        </div>
        <DataTable
          data-testid="journal-lines"
          label={t('ledger.journal.linesLabel')}
          columns={columns}
          rows={lines}
          getRowId={(line) => line.id ?? String(line.lineNo)}
          rowTestId={(line) => `journal-line-${line.lineNo}`}
          totals={{
            account: <span className="font-semibold">{t('ledger.journal.totals')}</span>,
            debit: <Money minor={debit} currency={currency} showCurrency={false} strong data-testid="journal-total-debit" />,
            credit: <Money minor={credit} currency={currency} showCurrency={false} strong data-testid="journal-total-credit" />,
          }}
        />
      </section>
    </>
  )
}
