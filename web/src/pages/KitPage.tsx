import { CheckCheck, Inbox, PanelRight, Printer } from 'lucide-react'
import { type ReactNode, useMemo, useState } from 'react'
import { Link } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { type Connection, ConnectorLines } from '@/components/kit/ConnectorLines'
import { type DataTableColumn, DataTable, type DataTableSort } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { EmptyState } from '@/components/kit/EmptyState'
import { KbdHint } from '@/components/kit/KbdHint'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money, MoneyCell } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { type CellValue, type MergedRegion, SpreadsheetGrid } from '@/components/kit/SpreadsheetGrid'
import { columnLetter } from '@/components/kit/spreadsheet-model'
import { defineStatuses, statusChipProps, type StatusTone } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Waterfall, type WaterfallStep } from '@/components/kit/Waterfall'
import { Button } from '@/components/ui/button'
import { type MessageKey, t } from '@/i18n'
import { ProblemError } from '@/lib/api'
import { sumMinor } from '@/lib/money'

/* ---------- Simulated data (fictional bank, couriers and amounts) ---------- */

type BankLineStatus = 'matched' | 'proposed' | 'unmatched' | 'excluded'

type BankLine = {
  id: string
  valueDate: string
  reference: string
  description: string
  amountMinor: number
  status: BankLineStatus
}

const LINE_STATUS = defineStatuses({
  matched: { tone: 'positive', label: 'kitPage.status.matched' },
  proposed: { tone: 'progress', label: 'kitPage.status.proposed' },
  unmatched: { tone: 'caution', label: 'kitPage.status.unmatched' },
  excluded: { tone: 'neutral', label: 'kitPage.status.excluded' },
})

const DESCRIPTIONS = [
  'SWIFT COURIER REMITTANCE',
  'NILE EXPRESS COD SETTLEMENT',
  'تحويل شيب هب - لوتس',
  'CANAL PAY PAYOUT',
  'BANK CHARGES',
  'تسوية نايل إكسبرس',
] as const

const STATUSES: readonly BankLineStatus[] = ['matched', 'matched', 'matched', 'proposed', 'unmatched', 'excluded']

/** Deterministic pseudo-random numbers, so the demo looks the same on every load. */
function seeded(seed: number) {
  let state = seed
  return () => {
    state = (state * 1_103_515_245 + 12_345) % 2_147_483_648
    return state / 2_147_483_648
  }
}

function makeBankLines(count: number): BankLine[] {
  const random = seeded(48)
  return Array.from({ length: count }, (_, index) => {
    const description = DESCRIPTIONS[Math.floor(random() * DESCRIPTIONS.length)]
    const charge = description === 'BANK CHARGES'
    const day = 1 + (index % 30)
    return {
      id: `BL-${String(index + 1).padStart(6, '0')}`,
      valueDate: `2026-11-${String(day).padStart(2, '0')}`,
      reference: `PCB${String(7_100_000 + index * 37).padStart(9, '0')}`,
      description,
      amountMinor: charge ? -Math.round(500 + random() * 4_500) * 10 : Math.round(20_000 + random() * 900_000) * 100,
      status: charge ? 'excluded' : STATUSES[Math.floor(random() * STATUSES.length)],
    }
  })
}

const SHEET: CellValue[][] = [
  ['Swift Courier · COD statement November 2026 (simulated)', null, null, null, null, null],
  ['Merchant: Sahra Botanicals (fictional)', null, null, 'Account 88-1204', null, null],
  ['#', 'رقم الشحنة', 'Order', 'Delivered on', 'مبلغ التحصيل', 'Fee'],
  [1, 'SWC-5501842', 'SB-104233', '01/11/2026', '1,250.00', '35.00'],
  [2, 'SWC-5501843', 'SB-104241', '01/11/2026', '845.50', '35.00'],
  [3, 'SWC-5501851', 'SB-104259', '02/11/2026', '2,310.00', '42.00'],
  [4, 'SWC-5501860', 'SB-104262', '02/11/2026', '١٬١٢٠٫٠٠', '35.00'],
  [5, 'SWC-5501877', 'SB-104270', '03/11/2026', '640.00', '28.00'],
  ['Total', null, null, null, '6,165.50', '175.00'],
]

const SHEET_MERGES: MergedRegion[] = [
  { row: 0, col: 0, rowSpan: 1, colSpan: 6 },
  { row: 1, col: 0, rowSpan: 1, colSpan: 3 },
  { row: 1, col: 3, rowSpan: 1, colSpan: 3 },
  { row: 8, col: 0, rowSpan: 1, colSpan: 4 },
]

type ListRow = { key: string; title: string; detail: string; amountMinor: number }

const LEFT_ROWS: ListRow[] = Array.from({ length: 12 }, (_, index) => ({
  key: `bank-${index + 1}`,
  title: `BL-${String(4_210 + index).padStart(6, '0')}`,
  detail: index % 3 === 0 ? 'SWIFT COURIER REMITTANCE' : index % 3 === 1 ? 'NILE EXPRESS COD SETTLEMENT' : 'تحويل شيب هب - لوتس',
  amountMinor: (180_000 + index * 23_450) * 100,
}))

const RIGHT_ROWS: ListRow[] = Array.from({ length: 16 }, (_, index) => ({
  key: `remit-${index + 1}`,
  title: `${index % 2 === 0 ? 'SWC' : 'NEX'}-R-${String(1_180 + index)}`,
  detail: index % 2 === 0 ? 'Swift Courier' : 'Nile Express',
  amountMinor: (60_000 + index * 9_870) * 100,
}))

const CONNECTIONS: Connection[] = [
  { id: 'c1', from: 'bank-1', to: 'remit-1', kind: 'confirmed', label: 'BL-004210 to SWC-R-1180' },
  { id: 'c2', from: 'bank-1', to: 'remit-3', kind: 'confirmed', label: 'BL-004210 to SWC-R-1182' },
  { id: 'c3', from: 'bank-2', to: 'remit-2', kind: 'confirmed', label: 'BL-004211 to NEX-R-1181' },
  { id: 'c4', from: 'bank-4', to: 'remit-5', kind: 'proposed', label: 'BL-004213 to SWC-R-1184 (proposed)' },
  { id: 'c5', from: 'bank-7', to: 'remit-9', kind: 'confirmed', label: 'BL-004216 to SWC-R-1188' },
  { id: 'c6', from: 'bank-11', to: 'remit-15', kind: 'proposed', label: 'BL-004220 to SWC-R-1194 (proposed)' },
  { id: 'c7', from: 'bank-12', to: 'remit-2', kind: 'proposed', label: 'BL-004221 to NEX-R-1181 (proposed)' },
]

const BALANCED_STEPS: WaterfallStep[] = [
  { kind: 'band', key: 'fees', label: t('kitPage.waterfall.fees'), amountMinor: 5_894_000, tone: 'neutral' },
  { kind: 'subtotal', key: 'remitted', label: t('kitPage.waterfall.remitted') },
  { kind: 'band', key: 'banked', label: t('kitPage.waterfall.banked'), amountMinor: 120_213_000, tone: 'money' },
  { kind: 'band', key: 'unexplained', label: t('kitPage.waterfall.unexplained'), amountMinor: 2_328_000, tone: 'negative' },
]

const UNBALANCED_STEPS: WaterfallStep[] = [
  { kind: 'band', key: 'fees', label: t('kitPage.waterfall.fees'), amountMinor: 1_120_000, tone: 'neutral' },
  { kind: 'subtotal', key: 'remitted', label: t('kitPage.waterfall.remitted') },
  { kind: 'band', key: 'banked', label: t('kitPage.waterfall.banked'), amountMinor: 30_400_050, tone: 'money' },
]

const TONES: { tone: StatusTone; label: MessageKey }[] = [
  { tone: 'neutral', label: 'kitPage.status.excluded' },
  { tone: 'info', label: 'kitPage.status.info' },
  { tone: 'progress', label: 'kitPage.status.proposed' },
  { tone: 'positive', label: 'kitPage.status.matched' },
  { tone: 'caution', label: 'kitPage.status.unmatched' },
  { tone: 'negative', label: 'kitPage.status.rejected' },
]

const columns: DataTableColumn<BankLine>[] = [
  { id: 'valueDate', header: t('kitPage.col.date'), width: 120, sortable: true, cell: (line) => <BusinessDate value={line.valueDate} format="short" /> },
  { id: 'reference', header: t('kitPage.col.reference'), width: 150, cell: (line) => <CodeId value={line.reference} /> },
  { id: 'description', header: t('kitPage.col.description'), cell: (line) => <BidiText className="block truncate">{line.description}</BidiText> },
  { id: 'status', header: t('kitPage.col.status'), width: 130, cell: (line) => <StatusChip {...statusChipProps(LINE_STATUS, line.status)} /> },
  {
    id: 'amount',
    header: t('kitPage.col.amount'),
    width: 150,
    numeric: true,
    sortable: true,
    cell: (line) => <MoneyCell minor={line.amountMinor} currency="EGP" showCurrency={false} />,
  },
]

function sortLines(lines: readonly BankLine[], sort: DataTableSort | null): BankLine[] {
  if (!sort) return [...lines]
  const direction = sort.direction === 'asc' ? 1 : -1
  return lines.toSorted((a, b) =>
    sort.columnId === 'amount' ? (a.amountMinor - b.amountMinor) * direction : a.valueDate.localeCompare(b.valueDate) * direction || a.id.localeCompare(b.id),
  )
}

/* ---------- Page ---------- */

/** /app/kit: every kit component with simulated data, for the lanes that build screens with it. */
export function KitPage() {
  const lines = useMemo(() => makeBankLines(2_000), [])
  const [sort, setSort] = useState<DataTableSort | null>({ columnId: 'valueDate', direction: 'desc' })
  const sorted = useMemo(() => sortLines(lines, sort), [lines, sort])
  const total = useMemo(() => sumMinor(lines.map((line) => line.amountMinor)), [lines])
  const [opened, setOpened] = useState<BankLine | null>(null)
  const [confirming, setConfirming] = useState(false)
  const [selectedColumns, setSelectedColumns] = useState<number[]>([1, 4])
  const [headerRows, setHeaderRows] = useState<number[]>([2])
  const [activeConnection, setActiveConnection] = useState<string | null>(null)

  return (
    <div className="space-y-10" data-testid="kit-page">
      <PageHeader
        eyebrow={t('kitPage.eyebrow')}
        title={t('kitPage.title')}
        description={t('kitPage.summary')}
        actions={
          <>
            <Button variant="outline" onClick={() => setOpened(sorted[0] ?? null)}>
              <PanelRight aria-hidden />
              {t('kitPage.openDrawer')}
            </Button>
            <Button onClick={() => setConfirming(true)}>
              <CheckCheck aria-hidden />
              {t('kitPage.openConfirm')}
            </Button>
          </>
        }
      />

      <KitSection id="money" title={t('kitPage.section.money')} hint={t('kitPage.section.moneyHint')}>
        <div className="panel p-4">
          <KeyValue
            columns={3}
            items={[
              { label: t('kitPage.example.positive'), value: <Money minor={120_213_000} currency="EGP" /> },
              { label: t('kitPage.example.negative'), value: <Money minor={-125_050} currency="EGP" /> },
              { label: t('kitPage.example.zero'), value: <Money minor={0} currency="EGP" /> },
              { label: t('kitPage.example.kwd'), value: <Money minor={1_234_567} currency="KWD" /> },
              { label: t('kitPage.example.emphasis'), value: <Money minor={2_328_000} currency="EGP" emphasis="money" strong /> },
              { label: t('kitPage.example.count'), value: <Num value={1_412} /> },
              { label: t('kitPage.example.date'), value: <BusinessDate value="2026-12-02" format="weekday" /> },
              { label: t('kitPage.example.code'), value: <CodeId value="SWC-R-1180" copyable /> },
            ]}
          />
        </div>
      </KitSection>

      <KitSection id="status" title={t('kitPage.section.status')} hint={t('kitPage.section.statusHint')}>
        <div className="panel flex flex-wrap gap-2 p-4">
          {TONES.map((item) => (
            <StatusChip key={item.tone} tone={item.tone} label={t(item.label)} />
          ))}
        </div>
      </KitSection>

      <KitSection id="table" title={t('kitPage.section.table')} hint={t('kitPage.section.tableHint')}>
        <DataTable
          data-testid="kit-table"
          label={t('kitPage.table.label')}
          columns={columns}
          rows={sorted}
          getRowId={(line) => line.id}
          sort={sort}
          onSortChange={setSort}
          onRowActivate={(line) => setOpened(line)}
          selectedRowId={opened?.id ?? null}
          totalCount={lines.length}
          totals={{
            description: <span className="font-semibold">{t('kitPage.table.total')}</span>,
            amount: <MoneyCell minor={total} currency="EGP" showCurrency={false} strong />,
          }}
          maxHeight={420}
        />
      </KitSection>

      <KitSection id="feedback" title={t('kitPage.section.feedback')}>
        <div className="grid gap-4 lg:grid-cols-2">
          <div className="space-y-3">
            <ProblemAlert
              error={new ProblemError({ status: 412, code: 'stale_version', title: t('kitPage.problem.stale'), detail: t('kitPage.problem.staleDetail') })}
              onRetry={() => undefined}
            />
            <ProblemAlert error={new ProblemError({ status: 0, title: '' })} />
          </div>
          <EmptyState icon={Inbox} title={t('kitPage.empty.title')} description={t('kitPage.empty.description')} />
        </div>
      </KitSection>

      <KitSection id="grid" title={t('kitPage.section.grid')} hint={t('kitPage.section.gridHint')}>
        <SpreadsheetGrid
          data-testid="kit-grid"
          label={t('kitPage.grid.label')}
          cells={SHEET}
          merges={SHEET_MERGES}
          selectedColumns={selectedColumns}
          onSelectedColumnsChange={setSelectedColumns}
          headerRows={headerRows}
          onHeaderRowsChange={setHeaderRows}
          mappedColumns={{ 1: 'AWB', 4: 'COD amount' }}
        />
        <p className="mt-2 text-xs text-ink-3" aria-live="polite">
          {t('kitPage.grid.selected', { columns: selectedColumns.length ? selectedColumns.toSorted((a, b) => a - b).map(columnLetter).join(', ') : t('kitPage.grid.none') })}
          {' · '}
          {t('kitPage.grid.headers', { rows: headerRows.length ? headerRows.toSorted((a, b) => a - b).map((row) => row + 1).join(', ') : t('kitPage.grid.none') })}
        </p>
      </KitSection>

      <KitSection id="connectors" title={t('kitPage.section.connectors')} hint={t('kitPage.section.connectorsHint')}>
        <ConnectorLines
          data-testid="kit-connectors"
          connections={CONNECTIONS}
          leftLabel={t('kitPage.connectors.left')}
          rightLabel={t('kitPage.connectors.right')}
          activeId={activeConnection}
          onActiveChange={setActiveConnection}
          height={320}
          left={<ConnectorList rows={LEFT_ROWS} />}
          right={<ConnectorList rows={RIGHT_ROWS} />}
        />
      </KitSection>

      <KitSection id="waterfall" title={t('kitPage.section.waterfall')} hint={t('kitPage.section.waterfallHint')}>
        <div className="grid gap-4 xl:grid-cols-2">
          <Waterfall
            title={t('kitPage.waterfall.balanced')}
            currency="EGP"
            total={{ key: 'collected', label: t('kitPage.waterfall.collected'), amountMinor: 128_435_000 }}
            steps={BALANCED_STEPS}
          />
          <Waterfall
            title={t('kitPage.waterfall.unbalanced')}
            currency="EGP"
            total={{ key: 'collected', label: t('kitPage.waterfall.collected'), amountMinor: 31_520_200 }}
            steps={UNBALANCED_STEPS}
          />
        </div>
      </KitSection>

      <div className="grid gap-10 lg:grid-cols-2">
        <KitSection id="print" title={t('kitPage.section.print')} hint={t('kitPage.section.printHint')}>
          <Button variant="outline" asChild>
            <Link to="/app/claims/CLM-000118/evidence">
              <Printer aria-hidden />
              {t('kitPage.section.printLink')}
            </Link>
          </Button>
        </KitSection>
        <KitSection id="palette" title={t('kitPage.section.palette')} hint={t('kitPage.section.paletteHint')}>
          <KbdHint keys="mod+k" />
        </KitSection>
      </div>

      <Drawer
        open={opened !== null}
        onOpenChange={(open) => !open && setOpened(null)}
        eyebrow={t('kitPage.drawer.eyebrow')}
        title={opened ? <span className="code-id">{opened.id}</span> : ''}
        data-testid="kit-drawer"
      >
        {opened ? (
          <KeyValue
            layout="inline"
            items={[
              { label: t('kitPage.drawer.account'), value: 'Pyramid Commercial Bank (fictional) · EGP current' },
              { label: t('kitPage.drawer.date'), value: <BusinessDate value={opened.valueDate} format="long" /> },
              { label: t('kitPage.drawer.amount'), value: <Money minor={opened.amountMinor} currency="EGP" strong /> },
              { label: t('kitPage.drawer.status'), value: <StatusChip {...statusChipProps(LINE_STATUS, opened.status)} /> },
              { label: t('kitPage.drawer.reference'), value: opened.reference, mono: true },
              { label: t('kitPage.drawer.description'), value: <BidiText>{opened.description}</BidiText> },
            ]}
          />
        ) : null}
      </Drawer>
      <ConfirmDialog
        open={confirming}
        onOpenChange={setConfirming}
        title={t('kitPage.confirm.title')}
        description={t('kitPage.confirm.description')}
        confirmLabel={t('kitPage.confirm.action')}
        icon={CheckCheck}
        onConfirm={() => new Promise((resolve) => setTimeout(resolve, 600))}
      />
    </div>
  )
}

function KitSection({ id, title, hint, children }: { id: string; title: string; hint?: string; children: ReactNode }) {
  return (
    <section aria-labelledby={`kit-${id}`} className="space-y-3">
      <div className="space-y-1">
        <h2 id={`kit-${id}`} className="text-base font-semibold text-ink">
          {title}
        </h2>
        {hint ? <p className="max-w-3xl text-[13px] text-ink-2">{hint}</p> : null}
      </div>
      {children}
    </section>
  )
}

function ConnectorList({ rows }: { rows: readonly ListRow[] }) {
  return (
    <ul className="divide-y divide-line">
      {rows.map((row) => (
        <li key={row.key} data-connector-key={row.key} className="flex items-center justify-between gap-3 px-3 py-2 text-[13px]">
          <span className="min-w-0">
            <span className="code-id block text-ink">{row.title}</span>
            <BidiText className="block truncate text-xs text-ink-3">{row.detail}</BidiText>
          </span>
          <Money minor={row.amountMinor} currency="EGP" showCurrency={false} />
        </li>
      ))}
    </ul>
  )
}
