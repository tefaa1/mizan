import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { FileSpreadsheet, FileUp, Info, Radio, Table2, X } from 'lucide-react'
import { type DragEvent, useRef, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { Drawer } from '@/components/kit/Drawer'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { TimeAgo } from '@/components/kit/TimeAgo'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Spinner } from '@/components/ui/spinner'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { useSession } from '@/features/auth/session'
import {
  applyFileProgress,
  type ImportFile,
  type ImportFileState,
  importFileQuery,
  importFilesQuery,
  type IngestionProgress,
  intakeKeys,
  isFileInFlight,
  type Party,
  UPLOAD_KINDS,
  rememberUploadedFile,
  requestFileSpotCheck,
  type Statement,
  type StatementKind,
  statementsQuery,
  uploadImportFile,
} from '@/features/intake/api'
import { DEFAULT_CURRENCY, OracleReportView } from '@/features/intake/OracleReport'
import { partyName, useParties } from '@/features/intake/parties'
import { codeLabel, FILE_STATE, oracleBadge, STATEMENT_STATE } from '@/features/intake/statuses'
import { NativeSelect } from '@/features/intake/ui'
import { useEventStream } from '@/hooks/useEventStream'
import { t, tOr } from '@/i18n'
import { newIdempotencyKey, toProblemError } from '@/lib/api'
import { formatDate, formatNumber } from '@/lib/format'
import { flattenPages, pagedTotal } from '@/lib/query'
import { cn } from '@/lib/utils'

/** States in which the layout can be mapped from the import center (a new template, or a new version of one). */
const MAPPABLE: readonly ImportFileState[] = ['NEEDS_MAPPING', 'REJECTED']
const FILE_STATES = Object.keys(FILE_STATE) as ImportFileState[]
const STOP_STATES: readonly ImportFileState[] = ['NEEDS_MAPPING', 'VERIFIED', 'UNVERIFIED', 'REJECTED', 'PUBLISHED']

function sizeText(bytes: number | undefined): string {
  if (bytes === undefined) return '—'
  if (bytes < 1024) return `${formatNumber(bytes)} B`
  if (bytes < 1024 * 1024) return `${formatNumber(bytes / 1024, { maximumFractionDigits: 1 })} KB`
  return `${formatNumber(bytes / (1024 * 1024), { maximumFractionDigits: 1 })} MB`
}

type DuplicateNotice = { fileId: string; name: string; uploadedAt: string | undefined }

/** Screen 7 (PRODUCT 10.4): upload, the files with their pipeline states (live over SSE), and the statements. */
export function ImportsPage() {
  const session = useSession()
  const queryClient = useQueryClient()
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'statements' ? 'statements' : 'files'
  const stateFilter = params.get('state') ?? ''
  const kindFilter = params.get('kind') ?? ''
  const search = params.get('q') ?? ''
  const [openFileId, setOpenFileId] = useState<string | null>(null)
  const [duplicate, setDuplicate] = useState<DuplicateNotice | null>(null)
  const [progress, setProgress] = useState<Record<string, IngestionProgress>>({})
  const parties = useParties()
  const canUpload = session.can('intake:upload')

  const setParam = (key: string, value: string) => {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    setParams(next, { replace: true })
  }

  const fileQuery = { state: stateFilter || undefined, kind: kindFilter || undefined, q: search.trim() || undefined }
  const files = useInfiniteQuery(importFilesQuery(fileQuery))
  const statements = useInfiniteQuery({ ...statementsQuery({}), enabled: tab === 'statements' })
  const fileRows = flattenPages(files.data)

  const stream = useEventStream<{ 'ingestion.file': IngestionProgress; 'ingestion.snapshot': unknown }>(['ingestion'], {
    'ingestion.file': (event) => {
      if (!event?.fileId || !event.state) return
      setProgress((current) => ({ ...current, [event.fileId]: event }))
      applyFileProgress(queryClient, event.fileId, event.state)
      if (STOP_STATES.includes(event.state)) {
        void queryClient.invalidateQueries({ queryKey: intakeKeys.filesAll })
        void queryClient.invalidateQueries({ queryKey: intakeKeys.file(event.fileId) })
        void queryClient.invalidateQueries({ queryKey: ['intake', 'statements'] })
      }
    },
    'ingestion.snapshot': () => {
      void queryClient.invalidateQueries({ queryKey: intakeKeys.filesAll })
    },
  })

  const upload = useMutation({
    mutationFn: ({ file, kind, counterparty }: { file: File; kind: StatementKind | null; counterparty: string | null }) =>
      uploadImportFile(file, { idempotencyKey: newIdempotencyKey(), kind, counterpartyPartyId: counterparty }),
    onSuccess: (response, { file }) => {
      const uploaded = response.file
      if (response.duplicateOf) {
        setDuplicate({ fileId: response.duplicateOf, name: uploaded?.fileName ?? file.name, uploadedAt: uploaded?.uploadedAt })
        setOpenFileId(null)
      } else {
        setDuplicate(null)
        toast.success(t('intake.imports.upload.done', { name: uploaded?.fileName ?? file.name }))
      }
      if (uploaded) rememberUploadedFile(queryClient, uploaded)
      if (tab !== 'files') setParam('tab', '')
      void queryClient.invalidateQueries({ queryKey: intakeKeys.filesAll })
    },
    onError: (error, { file }) => {
      const problem = toProblemError(error)
      toast.error(t('intake.imports.upload.failed', { name: file.name }), { description: problem.detail ?? problem.title })
    },
  })

  const columns: DataTableColumn<ImportFile>[] = [
    {
      id: 'file',
      header: t('intake.imports.col.file'),
      minWidth: 220,
      cell: (file) => (
        <span className="flex min-w-0 items-center gap-2">
          <FileSpreadsheet aria-hidden className="size-4 shrink-0 text-ink-3" />
          <BidiText className="truncate font-medium text-ink">{file.fileName}</BidiText>
          {duplicate?.fileId === file.id ? <span className="sr-only">{t('intake.imports.duplicateShort')}</span> : null}
        </span>
      ),
    },
    { id: 'kind', header: t('intake.imports.col.kind'), width: 170, cell: (file) => (file.kind ? codeLabel('kind', file.kind) : <span className="text-ink-3">—</span>) },
    {
      id: 'counterparty',
      header: t('intake.imports.col.counterparty'),
      width: 150,
      cell: (file) => <BidiText className="truncate">{file.counterpartyPartyId ? partyName(parties.byId.get(file.counterpartyPartyId)) : '—'}</BidiText>,
    },
    {
      id: 'state',
      header: t('intake.imports.col.state'),
      width: 230,
      cell: (file) => {
        const live = progress[file.id]
        const inFlight = isFileInFlight(file.state)
        return (
          <span className="flex min-w-0 items-center gap-2">
            <StatusChip {...statusChipProps(FILE_STATE, file.state)} data-testid={`imports-state-${file.id}`} />
            {inFlight && live?.step ? (
              <span className="text-[11px] whitespace-nowrap text-ink-3 tabular-nums">
                {t('intake.imports.progress', { step: tOr(`intake.step.${live.step}`, live.step), progress: live.progress ?? 0 })}
              </span>
            ) : null}
          </span>
        )
      },
    },
    {
      id: 'oracle',
      header: t('intake.imports.col.oracle'),
      width: 210,
      cell: (file) => {
        const badge = oracleBadge(file.state, file.oracleMethod, file.rejectReason)
        return (
          <span data-testid={`imports-oracle-${file.id}`} className="block min-w-0">
            {badge ? <StatusChip tone={badge.tone} label={badge.label} state={file.state === 'UNVERIFIED' ? 'SPOT_CHECK' : file.oracleMethod} /> : null}
          </span>
        )
      },
    },
    { id: 'rows', header: t('intake.imports.col.rows'), width: 80, numeric: true, cell: (file) => <Num value={file.rowCount} /> },
    { id: 'uploaded', header: t('intake.imports.col.uploaded'), width: 120, cell: (file) => <TimeAgo value={file.uploadedAt} /> },
    {
      id: 'actions',
      header: t('intake.imports.col.actions'),
      width: 170,
      cell: (file) => {
        if (file.statementId && file.state === 'PUBLISHED') {
          return (
            <Button asChild variant="ghost" size="sm">
              <Link to={`/app/statements/${file.statementId}`} data-testid={`imports-statement-link-${file.id}`}>
                {t('intake.imports.action.statement')}
              </Link>
            </Button>
          )
        }
        if (session.can('templates:author') && file.state && MAPPABLE.includes(file.state) && file.rejectReason !== 'UNSUPPORTED_FORMAT' && file.rejectReason !== 'UNSAFE_CONTENT') {
          return (
            <Button asChild variant={file.state === 'NEEDS_MAPPING' ? 'default' : 'outline'} size="sm">
              <Link to={`/app/imports/${file.id}/map`} data-testid={`imports-map-${file.id}`}>
                <Table2 aria-hidden />
                {file.state === 'NEEDS_MAPPING' ? t('intake.imports.action.map') : t('intake.imports.action.remap')}
              </Link>
            </Button>
          )
        }
        return null
      },
    },
  ]

  const statementColumns: DataTableColumn<Statement>[] = [
    {
      id: 'statement',
      header: t('intake.imports.col.statement'),
      minWidth: 200,
      cell: (statement) => <CodeId value={statement.statementKey ?? statement.statementRef ?? statement.id} />,
    },
    { id: 'kind', header: t('intake.imports.col.kind'), width: 170, cell: (statement) => codeLabel('kind', statement.kind) },
    {
      id: 'counterparty',
      header: t('intake.imports.col.counterparty'),
      width: 150,
      cell: (statement) => <BidiText className="truncate">{statement.counterpartyPartyId ? partyName(parties.byId.get(statement.counterpartyPartyId)) : '—'}</BidiText>,
    },
    { id: 'date', header: t('intake.imports.col.date'), width: 120, cell: (statement) => <BusinessDate value={statement.statementDate} /> },
    { id: 'revision', header: t('intake.imports.col.revision'), width: 64, numeric: true, cell: (statement) => <Num value={statement.revision} /> },
    { id: 'lines', header: t('intake.imports.col.lines'), width: 80, numeric: true, cell: (statement) => <Num value={statement.lineCount} /> },
    {
      id: 'net',
      header: t('intake.imports.col.net'),
      width: 150,
      numeric: true,
      cell: (statement) =>
        statement.computedNetMinor !== undefined ? <Money minor={statement.computedNetMinor} currency={statement.currency ?? DEFAULT_CURRENCY} /> : <span className="text-ink-3">—</span>,
    },
    { id: 'state', header: t('intake.imports.col.state'), width: 150, cell: (statement) => <StatusChip {...statusChipProps(STATEMENT_STATE, statement.state)} /> },
  ]

  const liveLabel =
    stream.status === 'open'
      ? t('intake.imports.live.open')
      : stream.status === 'reconnecting'
        ? t('intake.imports.live.reconnecting')
        : stream.status === 'idle'
          ? t('intake.imports.live.idle')
          : t('intake.imports.live.connecting')

  return (
    <div className="flex flex-col gap-4">
      <PageHeader
        title={t('intake.imports.title')}
        description={t('intake.imports.summary')}
        meta={
          <span className="inline-flex items-center gap-1.5 text-xs text-ink-3" role="status" data-testid="imports-live" data-stream={stream.status}>
            <Radio aria-hidden className={cn('size-3.5', stream.status === 'open' ? 'text-money' : 'text-ink-3')} />
            {liveLabel}
          </span>
        }
      />

      {canUpload ? <UploadZone parties={parties} busy={upload.isPending} onUpload={(file, kind, counterparty) => upload.mutate({ file, kind, counterparty })} /> : null}

      {duplicate ? (
        <div role="status" data-testid="imports-duplicate-notice" className="flex items-start gap-3 rounded-md border border-line-strong bg-subtle px-4 py-3 text-sm text-ink">
          <Info aria-hidden className="mt-0.5 size-4 shrink-0 text-ink-2" />
          <p className="min-w-0 flex-1">
            {t('intake.imports.duplicate', { name: duplicate.name, date: duplicate.uploadedAt ? formatDate(duplicate.uploadedAt) : '—' })}
          </p>
          <Button variant="ghost" size="icon-sm" aria-label={t('common.close')} onClick={() => setDuplicate(null)}>
            <X aria-hidden />
          </Button>
        </div>
      ) : null}

      <Tabs value={tab} onValueChange={(value) => setParam('tab', value === 'files' ? '' : value)}>
        <TabsList>
          <TabsTrigger value="files" data-testid="imports-tab-files">
            {t('intake.imports.tab.files')}
          </TabsTrigger>
          <TabsTrigger value="statements" data-testid="imports-tab-statements">
            {t('intake.imports.tab.statements')}
          </TabsTrigger>
        </TabsList>
        <TabsContent value="files" className="flex flex-col gap-3">
          <div className="flex flex-wrap items-end gap-3">
            <label className="flex min-w-56 flex-col gap-1 text-xs font-medium text-ink-2">
              {t('intake.imports.files.search')}
              <Input type="search" value={search} onChange={(event) => setParam('q', event.target.value)} className="h-8" data-testid="imports-search" />
            </label>
            <label className="flex w-52 flex-col gap-1 text-xs font-medium text-ink-2">
              {t('intake.imports.filter.state')}
              <NativeSelect value={stateFilter} onChange={(event) => setParam('state', event.target.value)} data-testid="imports-filter-state">
                <option value="">{t('intake.imports.filter.all')}</option>
                {FILE_STATES.map((state) => (
                  <option key={state} value={state}>
                    {t(FILE_STATE[state].label)}
                  </option>
                ))}
              </NativeSelect>
            </label>
            <label className="flex w-52 flex-col gap-1 text-xs font-medium text-ink-2">
              {t('intake.imports.filter.kind')}
              <NativeSelect value={kindFilter} onChange={(event) => setParam('kind', event.target.value)} data-testid="imports-filter-kind">
                <option value="">{t('intake.imports.filter.all')}</option>
                {UPLOAD_KINDS.map((kind) => (
                  <option key={kind} value={kind}>
                    {codeLabel('kind', kind)}
                  </option>
                ))}
              </NativeSelect>
            </label>
          </div>
          <DataTable
            label={t('intake.imports.files.label')}
            columns={columns}
            rows={fileRows}
            getRowId={(file) => file.id}
            rowTestId={(file) => `imports-row-${file.id}`}
            loading={files.isPending}
            error={files.error}
            onRetry={() => void files.refetch()}
            hasMore={files.hasNextPage}
            onLoadMore={() => void files.fetchNextPage()}
            loadingMore={files.isFetchingNextPage}
            totalCount={pagedTotal(files.data)}
            selectedRowId={openFileId ?? duplicate?.fileId ?? null}
            onRowActivate={(file) => setOpenFileId(file.id)}
            empty={{ title: t('intake.imports.files.empty'), description: t('intake.imports.files.emptyHint'), icon: FileUp }}
            data-testid="imports-files"
          />
        </TabsContent>
        <TabsContent value="statements">
          <DataTable
            label={t('intake.imports.statements.label')}
            columns={statementColumns}
            rows={flattenPages(statements.data)}
            getRowId={(statement) => statement.id}
            rowTestId={(statement) => `imports-statement-${statement.id}`}
            loading={statements.isPending}
            error={statements.error}
            onRetry={() => void statements.refetch()}
            hasMore={statements.hasNextPage}
            onLoadMore={() => void statements.fetchNextPage()}
            loadingMore={statements.isFetchingNextPage}
            totalCount={pagedTotal(statements.data)}
            onRowActivate={(statement) => void navigate(`/app/statements/${statement.id}`)}
            empty={{ title: t('intake.imports.statements.empty'), description: t('intake.imports.statements.emptyHint') }}
            data-testid="imports-statements"
          />
        </TabsContent>
      </Tabs>

      <FileDrawer fileId={openFileId} onClose={() => setOpenFileId(null)} parties={parties.byId} />
    </div>
  )
}

function UploadZone({
  parties,
  busy,
  onUpload,
}: {
  parties: { providers: Party[]; banks: Party[] }
  busy: boolean
  onUpload: (file: File, kind: StatementKind | null, counterparty: string | null) => void
}) {
  const inputRef = useRef<HTMLInputElement>(null)
  const [dragging, setDragging] = useState(false)
  const [kind, setKind] = useState('')
  const [counterparty, setCounterparty] = useState('')

  const send = (fileList: FileList | null) => {
    const file = fileList?.[0]
    if (!file) return
    onUpload(file, (kind || null) as StatementKind | null, counterparty || null)
  }

  const onDrop = (event: DragEvent<HTMLDivElement>) => {
    event.preventDefault()
    setDragging(false)
    send(event.dataTransfer.files)
  }

  return (
    <section aria-labelledby="imports-upload-title" className="panel flex flex-col gap-3 p-4 md:flex-row md:items-stretch">
      <div
        onDragOver={(event) => {
          event.preventDefault()
          setDragging(true)
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={onDrop}
        data-testid="imports-dropzone"
        data-dragging={dragging || undefined}
        className={cn(
          'flex min-h-28 flex-1 flex-col items-center justify-center gap-2 rounded-md border-2 border-dashed px-4 py-5 text-center transition-colors',
          dragging ? 'border-money bg-money-subtle' : 'border-line-strong bg-subtle',
        )}
      >
        <h2 id="imports-upload-title" className="text-sm font-semibold text-ink">
          {t('intake.imports.upload.title')}
        </h2>
        <p className="text-sm text-ink-2">{dragging ? t('intake.imports.upload.dropActive') : t('intake.imports.upload.drop')}</p>
        <div className="flex items-center gap-2">
          <Button type="button" size="sm" onClick={() => inputRef.current?.click()} disabled={busy} data-testid="imports-upload-button">
            {busy ? <Spinner /> : <FileUp aria-hidden />}
            {t('intake.imports.upload.choose')}
          </Button>
          <input
            ref={inputRef}
            type="file"
            className="sr-only"
            tabIndex={-1}
            aria-label={t('intake.imports.upload.title')}
            accept=".csv,.xlsx,.sta,.mt940,.txt,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            data-testid="imports-upload-input"
            onChange={(event) => {
              send(event.target.files)
              event.target.value = ''
            }}
          />
        </div>
        <p className="text-[11px] text-ink-3">{t('intake.imports.upload.hint')}</p>
      </div>
      <div className="flex flex-col gap-3 md:w-64">
        <label className="flex flex-col gap-1 text-xs font-medium text-ink-2">
          {t('intake.imports.upload.kind')}
          <NativeSelect value={kind} onChange={(event) => setKind(event.target.value)} data-testid="imports-upload-kind">
            <option value="">{t('intake.imports.upload.kindAuto')}</option>
            {UPLOAD_KINDS.map((code) => (
              <option key={code} value={code}>
                {codeLabel('kind', code)}
              </option>
            ))}
          </NativeSelect>
        </label>
        <label className="flex flex-col gap-1 text-xs font-medium text-ink-2">
          {t('intake.imports.upload.counterparty')}
          <NativeSelect value={counterparty} onChange={(event) => setCounterparty(event.target.value)} data-testid="imports-upload-counterparty">
            <option value="">{t('intake.imports.upload.counterpartyAuto')}</option>
            {[...parties.providers, ...parties.banks].map((party) => (
              <option key={party.id} value={party.id}>
                {partyName(party)}
              </option>
            ))}
          </NativeSelect>
        </label>
      </div>
    </section>
  )
}

function FileDrawer({ fileId, onClose, parties }: { fileId: string | null; onClose: () => void; parties: Map<string, Party> }) {
  const session = useSession()
  const queryClient = useQueryClient()
  const detail = useQuery({ ...importFileQuery(fileId ?? ''), enabled: !!fileId })
  const spotCheck = useMutation({
    mutationFn: (id: string) => requestFileSpotCheck(id),
    onSuccess: () => {
      toast.success(t('intake.imports.detail.spotCheckOpened'))
      if (fileId) void queryClient.invalidateQueries({ queryKey: intakeKeys.file(fileId) })
    },
    onError: (error) => toast.error(toProblemError(error).title),
  })
  const file = detail.data?.file
  const currency = detail.data?.lastPreview?.header?.currency ?? DEFAULT_CURRENCY

  return (
    <Drawer open={!!fileId} onOpenChange={(open) => (open ? undefined : onClose())} title={file?.fileName ?? t('intake.imports.detail.title')} eyebrow={t('intake.imports.detail.title')} size="lg" data-testid="imports-detail">
      {detail.isPending ? (
        <Spinner />
      ) : detail.error ? (
        <ProblemAlert error={detail.error} onRetry={() => void detail.refetch()} />
      ) : file ? (
        <div className="flex flex-col gap-5">
          <div className="flex flex-wrap items-center gap-2">
            <StatusChip {...statusChipProps(FILE_STATE, file.state)} size="md" />
            {file.rejectReason ? <span className="text-sm text-negative">{codeLabel('rejectReason', file.rejectReason)}</span> : null}
          </div>
          <KeyValue
            items={[
              { label: t('intake.imports.col.kind'), value: file.kind ? codeLabel('kind', file.kind) : '—' },
              { label: t('intake.imports.col.counterparty'), value: <BidiText>{file.counterpartyPartyId ? partyName(parties.get(file.counterpartyPartyId)) : '—'}</BidiText> },
              { label: t('intake.imports.detail.format'), value: file.format ? codeLabel('format', file.format) : '—' },
              { label: t('intake.imports.detail.size'), value: sizeText(file.sizeBytes), numeric: true },
              { label: t('intake.imports.detail.rows'), value: <Num value={file.rowCount} />, numeric: true },
              { label: t('intake.imports.detail.errors'), value: <Num value={file.errorCount ?? 0} />, numeric: true },
              {
                label: t('intake.imports.detail.template'),
                value: detail.data?.template ? `${detail.data.template.name ?? ''} v${detail.data.template.templateVersion ?? ''}` : t('intake.imports.detail.noTemplate'),
              },
              { label: t('intake.imports.detail.sha'), value: <CodeId value={(file.sha256Hex ?? '').slice(0, 16)} />, mono: true },
            ]}
          />
          <section className="flex flex-col gap-2">
            <h3 className="text-sm font-semibold">{t('intake.imports.detail.oracle')}</h3>
            {detail.data?.oracle ? <OracleReportView report={detail.data.oracle} currency={currency} /> : <p className="text-sm text-ink-3">{t('intake.imports.detail.noOracle')}</p>}
          </section>
          {detail.data?.errors && detail.data.errors.length > 0 ? (
            <section className="flex flex-col gap-2">
              <h3 className="text-sm font-semibold">{t('intake.imports.detail.errors')}</h3>
              <ul className="flex flex-col gap-1 text-sm">
                {detail.data.errors.slice(0, 50).map((error, index) => (
                  <li key={`${error.row}-${error.column}-${index}`} className="flex gap-2">
                    <span className="w-12 shrink-0 text-end text-ink-3 tabular-nums">{error.row}</span>
                    <span className="w-10 shrink-0 font-mono text-xs text-ink-2">{error.column}</span>
                    <BidiText className="min-w-0">{error.message}</BidiText>
                  </li>
                ))}
              </ul>
            </section>
          ) : null}
          <div className="flex flex-wrap gap-2">
            {file.state === 'UNVERIFIED' && session.can('intake:upload') && !detail.data?.spotCheck ? (
              <Button onClick={() => spotCheck.mutate(file.id)} disabled={spotCheck.isPending} data-testid="imports-request-spot-check">
                {spotCheck.isPending ? <Spinner /> : null}
                {t('intake.imports.detail.requestSpotCheck')}
              </Button>
            ) : null}
            {file.statementId ? (
              <Button asChild variant="outline">
                <Link to={`/app/statements/${file.statementId}`}>{t('intake.imports.action.statement')}</Link>
              </Button>
            ) : null}
            {session.can('templates:author') && file.rejectReason !== 'UNSUPPORTED_FORMAT' && file.rejectReason !== 'UNSAFE_CONTENT' && !isFileInFlight(file.state) ? (
              <Button asChild variant="outline">
                <Link to={`/app/imports/${file.id}/map`}>{file.state === 'NEEDS_MAPPING' ? t('intake.imports.action.map') : t('intake.imports.action.remap')}</Link>
              </Button>
            ) : null}
          </div>
        </div>
      ) : null}
    </Drawer>
  )
}
