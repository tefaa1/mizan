import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { CircleAlert, CircleCheck, Play, ShieldCheck, Trash2, TriangleAlert, Zap } from 'lucide-react'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useParams } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { Money } from '@/components/kit/Money'
import { Num } from '@/components/kit/Num'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { SpreadsheetGrid } from '@/components/kit/SpreadsheetGrid'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Spinner } from '@/components/ui/spinner'
import { Switch } from '@/components/ui/switch'
import { useSession } from '@/features/auth/session'
import { AiTraceDrawer } from '@/features/ai/public'
import { draftReason, isDrafting } from '@/features/intake/ai-draft'
import { AiDraftPanel } from '@/features/intake/AiDraft'
import {
  activateTemplate,
  type AiTemplate,
  type CanonicalField,
  gridQuery,
  type FileDetail,
  type ImportFileGrid,
  type ImportTemplate,
  importFileQuery,
  type IngestionProgress,
  intakeKeys,
  type MappingPreview,
  type Party,
  R1_KINDS,
  requestSpotCheck,
  saveMapping,
  type StatementKind,
  templatesQuery,
  type TemplateMappingResponse,
} from '@/features/intake/api'
import { DATE_PATTERNS, type DateOrder, type DecimalSeparator, type DigitSet, readAmount, type SignConvention, type ThousandsSeparator } from '@/features/intake/detect'
import {
  cellRefOf,
  columnLetter,
  columnSamples,
  detectFooterLabel,
  distinctValues,
  headerPath,
  normalizeForMatch,
  sheetNames,
  toGridModel,
  valueAt,
} from '@/features/intake/grid-model'
import { partyName, type PartyDirectory, useParties } from '@/features/intake/parties'
import {
  bindColumn,
  bindingOf,
  CODE_VALUES,
  dataStartRow,
  emptySource,
  FIELD_SPECS,
  fieldsFor,
  fileStem,
  formFromDsl,
  guessCounterparty,
  initialForm,
  isR1Kind,
  knownValueMaps,
  type MapperForm,
  mappingRequest,
  prefillValueMap,
  problemsOf,
  requestSignature,
  SOURCE_KINDS,
  type SourceKind,
  suggestFormats,
  SUMMARY_KEYS,
  type SummaryKey,
  summaryLabel,
  type SummarySource,
  warningsOf,
} from '@/features/intake/mapping'
import { DEFAULT_CURRENCY, TotalsTable } from '@/features/intake/OracleReport'
import { codeLabel, FILE_STATE, ORACLE_VERDICT, TEMPLATE_STATE, verdictOf } from '@/features/intake/statuses'
import { q } from '@/features/intake/testids'
import { Field, NativeSelect, Section, SelectField } from '@/features/intake/ui'
import { useEventStream } from '@/hooks/useEventStream'
import { type MessageKey, t, tOr } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { cn } from '@/lib/utils'

/** Settings the person changed by hand; suggestions from the mapped columns never overwrite them. */
type Touched = Partial<Record<'dates' | 'digits' | 'decimalSeparator' | 'thousandsSeparator' | 'sign', true>>

const LIVE_DELAY_MS = 900

type CheckResult = TemplateMappingResponse & { signature: string }

const DIGIT_SETS: readonly DigitSet[] = ['AUTO', 'LATIN', 'ARABIC_INDIC']
const DECIMALS: readonly DecimalSeparator[] = ['DOT', 'COMMA', 'ARABIC']
const THOUSANDS: readonly ThousandsSeparator[] = ['NONE', 'COMMA', 'DOT', 'SPACE', 'ARABIC']
const SIGNS: readonly SignConvention[] = ['SIGNED', 'PARENTHESES', 'TRAILING_MINUS', 'DEBIT_CREDIT']
const DATE_ORDERS: readonly DateOrder[] = ['DMY', 'YMD', 'MDY', 'EXCEL_SERIAL_1900', 'EXCEL_SERIAL_1904']

function fieldLabel(field: CanonicalField): string {
  return t(`intake.field.${field}` as MessageKey)
}

/** Screen 8 (PRODUCT 10.4): map a layout cell by cell, prove it with the oracle, and activate it. */
export function MapperPage() {
  const { id = '' } = useParams()
  const queryClient = useQueryClient()
  const detail = useQuery({ ...importFileQuery(id), refetchInterval: (query) => (isDrafting(query.state.data?.aiDraft) ? 1500 : false) })
  const parties = useParties()
  const templates = useQuery(templatesQuery({}))
  const firstGrid = useQuery({ ...gridQuery(id, null), enabled: !!detail.data?.file })
  const [traceId, setTraceId] = useState<string | null>(null)
  // a finished AI draft is a new template: load it, then start the mapper again from it
  const draftedId = detail.data?.aiDraft?.state === 'DRAFTED' ? detail.data.aiDraft.correlationId : null
  const landed = !!draftedId && !!templates.data?.some((template: AiTemplate) => template.aiCorrelationId === draftedId)
  useEffect(() => {
    if (draftedId && !landed) void queryClient.invalidateQueries({ queryKey: ['intake', 'templates'] })
  }, [draftedId, landed, queryClient])

  if (detail.isPending || (detail.data?.file && (firstGrid.isPending || !parties.ready || templates.isPending))) {
    return (
      <div className="flex items-center gap-2 p-6 text-sm text-ink-2" role="status">
        <Spinner /> {t('intake.mapper.loading')}
      </div>
    )
  }
  if (detail.error || !detail.data?.file) {
    return (
      <div className="flex flex-col gap-4">
        <PageHeader title={t('intake.mapper.title')} description={t('intake.mapper.summary')} />
        <ProblemAlert error={detail.error} onRetry={() => void detail.refetch()} />
      </div>
    )
  }
  if (firstGrid.error || !firstGrid.data) {
    return (
      <div className="flex flex-col gap-4">
        <PageHeader title={t('intake.mapper.title')} description={t('intake.mapper.summary')} />
        <ProblemAlert error={firstGrid.error} onRetry={() => void firstGrid.refetch()} />
      </div>
    )
  }
  const initial = startForm(detail.data, firstGrid.data, parties, templates.data ?? [])
  return (
    <>
      <Mapper key={landed ? `${id}:${draftedId}` : id} detail={detail.data} parties={parties} templates={templates.data ?? []} initial={initial} onTrace={setTraceId} />
      <AiTraceDrawer correlationId={traceId} onClose={() => setTraceId(null)} reasonLabel={draftReason} />
    </>
  )
}

type InitialForm = { form: MapperForm; unresolved: CanonicalField[]; draftId: string | null; touched: Touched; aiDraft: ImportTemplate | null }

/** The form a mapping starts from: a DRAFT already previewed on this file is resumed, else a fresh form. */
function startForm(detail: FileDetail, grid: ImportFileGrid, parties: PartyDirectory, templates: readonly ImportTemplate[]): InitialForm {
  const file = detail.file!
  const format = file.format ?? 'XLSX'
  const kind: StatementKind = isR1Kind(file.kind) ? file.kind : 'REMITTANCE'
  const candidates = kind === 'BANK' ? parties.banks : parties.providers
  const counterparty = file.counterpartyPartyId || guessCounterparty(file.fileName ?? '', candidates)?.id || ''
  const base = initialForm(kind, { counterpartyPartyId: counterparty, name: fileStem(file.fileName ?? ''), dataSheet: format === 'XLSX' ? (grid.sheet ?? '') : '' })
  const drafts = templates.filter((template) => template.state === 'DRAFT' && template.previewImportFileId === file.id)
  const draft = drafts.find((template) => template.id === detail.lastPreview?.templateId) ?? drafts[0]
  if (!draft) return { form: base, unresolved: [], draftId: null, touched: {}, aiDraft: null }
  const resumed = formFromDsl({ ...base, kind: draft.kind ?? kind, counterpartyPartyId: draft.counterpartyPartyId ?? counterparty, name: draft.name ?? base.name }, draft.dsl, toGridModel(grid))
  return { form: resumed.form, unresolved: resumed.unresolved, draftId: draft.id ?? null, aiDraft: draft.source === 'AI_DRAFT' ? draft : null, touched: { dates: true, digits: true, decimalSeparator: true, thousandsSeparator: true, sign: true } }
}

function Mapper({ detail, parties, templates, initial, onTrace }: { detail: FileDetail; parties: PartyDirectory; templates: readonly ImportTemplate[]; initial: InitialForm; onTrace: (correlationId: string) => void }) {
  const file = detail.file!
  const fileId = file.id
  const format = file.format ?? 'XLSX'
  const session = useSession()
  const queryClient = useQueryClient()
  const canAuthor = session.can('templates:author')
  const canActivate = session.can('templates:activate')

  // ------------------------------------------------------------------ grids
  const [viewSheet, setViewSheet] = useState<string | null>(null)
  const viewGrid = useQuery(gridQuery(fileId, viewSheet))
  const viewModel = useMemo(() => (viewGrid.data ? toGridModel(viewGrid.data) : undefined), [viewGrid.data])
  const sheets = sheetNames(viewGrid.data)

  // ------------------------------------------------------------------ form
  const [form, setForm] = useState<MapperForm>(initial.form)
  const [touched, setTouched] = useState<Touched>(initial.touched)
  const [selectedColumn, setSelectedColumn] = useState<number | null>(null)
  const [unresolved, setUnresolved] = useState<CanonicalField[]>(initial.unresolved)
  const draftRef = useRef<string | null>(initial.draftId)

  const dataSheet = form?.dataSheet || null
  const dataGrid = useQuery({ ...gridQuery(fileId, dataSheet), enabled: !!form && format === 'XLSX' && !!dataSheet && dataSheet !== viewGrid.data?.sheet })
  const dataModel = useMemo(() => {
    if (!form) return viewModel
    if (format !== 'XLSX' || !dataSheet || dataSheet === viewGrid.data?.sheet) return viewModel
    return dataGrid.data ? toGridModel(dataGrid.data) : undefined
  }, [form, format, dataSheet, viewGrid.data, viewModel, dataGrid.data])

  const summarySheet = form ? form.summarySheet || form.dataSheet || null : null
  const summaryGrid = useQuery({ ...gridQuery(fileId, summarySheet), enabled: !!form && format === 'XLSX' && !!summarySheet })
  const summaryModel = useMemo(() => {
    if (format !== 'XLSX') return dataModel
    return summaryGrid.data ? toGridModel(summaryGrid.data) : undefined
  }, [format, dataModel, summaryGrid.data])

  const known = useMemo(() => knownValueMaps(templates.filter((template) => template.state === 'ACTIVE' || template.state === 'RETIRED')), [templates])

  const update = useCallback((change: (current: MapperForm) => MapperForm) => setForm((current) => change(current)), [])

  /** Number and date settings follow the mapped columns until the person sets them. */
  const withSuggestions = useCallback(
    (next: MapperForm): MapperForm => {
      const suggestion = suggestFormats(next, dataModel)
      if (!suggestion) return next
      const numbers = { ...next.numbers }
      if (!touched.digits) numbers.digits = suggestion.numbers.digits
      if (!touched.decimalSeparator) numbers.decimalSeparator = suggestion.numbers.decimalSeparator
      if (!touched.thousandsSeparator) numbers.thousandsSeparator = suggestion.numbers.thousandsSeparator
      if (!touched.sign) numbers.sign = suggestion.numbers.sign
      const dates = !touched.dates && suggestion.dates ? suggestion.dates : next.dates
      return { ...next, numbers, dates }
    },
    [dataModel, touched],
  )

  const bind = (column: number, field: CanonicalField | null) => {
    update((current) => {
      let next = bindColumn(current, column, field)
      if (field && CODE_VALUES[field] && dataModel) {
        const exclude = new Set(current.headerRows.map((row) => normalizeForMatch(cellRefText(dataModel, row, column))))
        next = prefillValueMap(next, field, distinctValues(dataModel, column, dataStartRow(next), exclude).map((entry) => entry.value), known)
      }
      return withSuggestions(next)
    })
  }

  const setHeaderRows = (rows: number[]) => update((current) => withSuggestions({ ...current, headerRows: [...rows].sort((a, b) => a - b) }))

  // ------------------------------------------------------------------ check (POST mapping), serialized
  const context = useMemo(() => ({ format, model: dataModel }), [format, dataModel])
  const needsCounterparty = form?.kind === 'REMITTANCE' || form?.kind === 'COURIER_RESPONSE' || form?.kind === 'BANK'
  const problems = form ? problemsOf(form, { ...context, needsCounterparty }) : []
  const warnings = form ? warningsOf(form, context) : []
  const request = form && problems.length === 0 ? mappingRequest(form, context, null) : null
  const signature = request ? requestSignature(request) : null

  const [checked, setResult] = useState<CheckResult | null>(null)
  // An untouched AI draft was already checked by the server: show that check. Saving it again would make it a manual one.
  const [aiTemplate] = useState(initial.aiDraft)
  const [aiPreview] = useState(detail.lastPreview)
  const [aiForm] = useState(initial.form)
  const pristineAi = !!aiTemplate && aiPreview?.templateId === aiTemplate.id && form === aiForm
  const result: CheckResult | null = checked ?? (pristineAi && aiTemplate && signature ? { template: aiTemplate, preview: aiPreview, signature } : null)
  const [checkError, setCheckError] = useState<unknown>(null)
  const [pending, setPending] = useState(0)
  const [live, setLive] = useState(true)
  const queue = useRef<Promise<void>>(Promise.resolve())
  const sentSignature = useRef<string | null>(null)
  const liveTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)

  const runCheck = useCallback(
    (current: MapperForm) => {
      clearTimeout(liveTimer.current)
      const sig = requestSignature(mappingRequest(current, context, null))
      sentSignature.current = sig
      setPending((count) => count + 1)
      const run = queue.current.then(async () => {
        try {
          const response = await saveMapping(fileId, mappingRequest(current, context, draftRef.current))
          if (response.template?.id) draftRef.current = response.template.id
          setResult({ ...response, signature: sig })
          setCheckError(null)
          void queryClient.invalidateQueries({ queryKey: intakeKeys.file(fileId) })
        } catch (error) {
          setCheckError(error)
          if (sentSignature.current === sig) sentSignature.current = null
        } finally {
          setPending((count) => count - 1)
        }
      })
      queue.current = run.catch(() => undefined)
    },
    [context, fileId, queryClient],
  )

  useEffect(() => {
    if (pristineAi || !live || !form || !signature || !canAuthor || signature === sentSignature.current) return
    clearTimeout(liveTimer.current)
    const snapshot = form
    liveTimer.current = setTimeout(() => runCheck(snapshot), LIVE_DELAY_MS)
    return () => clearTimeout(liveTimer.current)
  }, [pristineAi, live, form, signature, canAuthor, runCheck])

  // ------------------------------------------------------------------ activation
  const [activated, setActivated] = useState<ImportTemplate | null>(null)
  const [fileState, setFileState] = useState<IngestionProgress | null>(null)
  const activate = useMutation({
    mutationFn: (template: ImportTemplate) => activateTemplate(template.id ?? '', template.version ?? 0),
    onSuccess: (template) => {
      setActivated(template)
      if (pristineAi) {
        setResult(result)
        sentSignature.current = signature
      }
      draftRef.current = null
      update((current) => ({ ...current, baseTemplateId: template.id ?? '' }))
      toast.success(t('intake.mapper.activated'))
      void queryClient.invalidateQueries({ queryKey: intakeKeys.filesAll })
      void queryClient.invalidateQueries({ queryKey: ['intake', 'templates'] })
    },
    onError: (error) => toast.error(toProblemError(error).title, { description: toProblemError(error).detail }),
  })
  const spotCheck = useMutation({
    mutationFn: (templateId: string) => requestSpotCheck(fileId, templateId),
    onSuccess: () => toast.success(t('intake.mapper.spotCheckOpened')),
    onError: (error) => toast.error(toProblemError(error).title, { description: toProblemError(error).detail }),
  })

  useEventStream<{ 'ingestion.file': IngestionProgress }>(
    ['ingestion'],
    {
      'ingestion.file': (event) => {
        if (event?.fileId !== fileId) return
        setFileState(event)
        void queryClient.invalidateQueries({ queryKey: intakeKeys.file(fileId) })
      },
    },
    { enabled: !!activated },
  )
  const liveFile = useQuery({ ...importFileQuery(fileId), enabled: !!activated, refetchInterval: activated ? 4000 : false })
  const afterState = fileState?.state ?? (activated ? liveFile.data?.file?.state : undefined)
  const statementId = liveFile.data?.file?.statementId

  // ------------------------------------------------------------------ render
  if (!form || !viewModel) {
    if (viewGrid.error) return <ProblemAlert error={viewGrid.error} onRetry={() => void viewGrid.refetch()} />
    return (
      <div className="flex items-center gap-2 p-6 text-sm text-ink-2" role="status">
        <Spinner /> {t('intake.mapper.loading')}
      </div>
    )
  }

  const verdict = verdictOf(result?.preview)
  const fresh = !!result && result.signature === signature
  const spotCheckPassed = !!result?.template?.spotCheckPassed
  const canActivateNow = canActivate && fresh && !!result?.template && (verdict === 'PASSED' || (verdict === 'SPOT_CHECK_REQUIRED' && spotCheckPassed)) && !activated
  const viewingDataSheet = format !== 'XLSX' || !viewGrid.data?.sheet || viewGrid.data.sheet === form.dataSheet
  const gridMapped: Record<number, string> = {}
  if (viewingDataSheet) for (const binding of form.bindings) gridMapped[binding.column] = fieldLabel(binding.field)
  const kindFields = fieldsFor(form.kind)
  const selectedBinding = selectedColumn !== null ? bindingOf(form, selectedColumn) : undefined
  const counterparties: Party[] = form.kind === 'BANK' ? parties.banks : parties.providers
  const baseOptions = templates.filter((template) => template.state === 'ACTIVE' && template.kind === form.kind && (!form.counterpartyPartyId || template.counterpartyPartyId === form.counterpartyPartyId))
  const footer = dataModel ? detectFooterLabel(dataModel, dataStartRow(form)) : null
  const currency = result?.preview?.header?.currency ?? (form.currency || DEFAULT_CURRENCY)
  const baseline = file.state === 'NEEDS_MAPPING'
  const preview: MappingPreview | undefined = result?.preview ?? detail.lastPreview

  return (
    <div className="flex flex-col gap-4" data-testid="mapper-page">
      <PageHeader
        title={t('intake.mapper.title')}
        eyebrow={<BidiText>{file.fileName}</BidiText>}
        description={t('intake.mapper.summary')}
        actions={
          <Button asChild variant="outline" size="sm">
            <Link to="/app/imports">{t('intake.mapper.goImports')}</Link>
          </Button>
        }
      />

      {baseline || file.state === 'REJECTED' ? (
        <div role="alert" data-testid="mapper-baseline" data-tone="negative" className="flex items-start gap-3 rounded-md border border-negative-line bg-negative-subtle px-4 py-3 text-sm">
          <CircleAlert aria-hidden className="mt-0.5 size-4 shrink-0 text-negative" />
          <div className="min-w-0">
            <p className="font-semibold text-negative">{t('intake.mapper.baseline.title')}</p>
            <p className="text-ink">
              {baseline
                ? t('intake.mapper.baseline.body', { name: file.fileName ?? '' })
                : t('intake.mapper.baseline.rejected', { reason: codeLabel('rejectReason', file.rejectReason) })}
            </p>
            {detail.errors && detail.errors.length > 0 ? (
              <ul className="mt-1 list-disc ps-5 text-xs text-ink-2">
                {detail.errors.slice(0, 3).map((error, index) => (
                  <li key={index}>
                    <BidiText>{error.message}</BidiText>
                  </li>
                ))}
              </ul>
            ) : null}
          </div>
          <StatusChip {...statusChipProps(FILE_STATE, file.state)} className="ms-auto" />
        </div>
      ) : null}

      <AiDraftPanel detail={detail} preview={preview} summarySheet={form.summarySheet === form.dataSheet ? '' : form.summarySheet} onTrace={onTrace} />

      <div className="grid min-w-0 gap-4 xl:grid-cols-[minmax(0,3fr)_minmax(22rem,2fr)]">
        {/* Grid */}
        <div className="flex min-w-0 flex-col gap-2">
          {sheets.length > 1 ? (
            <div role="tablist" aria-label={t('intake.mapper.sheet')} className="flex flex-wrap gap-1" data-testid="mapper-sheets">
              {sheets.map((sheet) => {
                const selected = (viewGrid.data?.sheet ?? '') === sheet.name
                return (
                  <button
                    key={sheet.name}
                    type="button"
                    role="tab"
                    aria-selected={selected}
                    onClick={() => setViewSheet(sheet.name)}
                    className={cn(
                      'rounded-md border px-2.5 py-1 text-xs font-medium',
                      selected ? 'border-money bg-money-subtle text-money' : 'border-line bg-surface text-ink-2 hover:bg-hover',
                    )}
                    data-testid={`mapper-sheet-${q(sheet.name) || 'sheet'}`}
                  >
                    <BidiText>{sheet.hidden ? t('intake.mapper.sheetHidden', { name: sheet.name }) : sheet.name}</BidiText>
                  </button>
                )
              })}
            </div>
          ) : null}
          {viewGrid.isFetching && !viewGrid.data ? <Spinner /> : null}
          {viewingDataSheet && (preview?.bindings?.length ?? 0) > 0 ? (
            <ul className="flex flex-wrap gap-1.5" aria-label={t('intake.ai.chips')}>
              {preview!.bindings!.map((binding) => (
                <li key={binding.field}>
                  <button
                    type="button"
                    data-testid="intake-mapper-binding-chip"
                    data-field={binding.field}
                    data-cells={binding.cells.join(' ')}
                    title={fieldLabel(binding.field)}
                    className="rounded border border-line bg-surface px-1.5 py-0.5 text-[11px] text-ink-2 hover:bg-hover"
                    onMouseEnter={() => setSelectedColumn(columnOf(binding.cells.at(-1)))}
                    onFocus={() => setSelectedColumn(columnOf(binding.cells.at(-1)))}
                    onClick={() => setSelectedColumn(columnOf(binding.cells.at(-1)))}
                  >
                    <BidiText>{binding.headerPath.join(' / ')}</BidiText>
                  </button>
                </li>
              ))}
            </ul>
          ) : null}
          <SpreadsheetGrid
            data-testid="mapper-grid"
            label={t('intake.mapper.gridLabel', { name: file.fileName ?? '' })}
            cells={viewModel.cells}
            merges={viewModel.merges}
            multiple={false}
            selectedColumns={viewingDataSheet && selectedColumn !== null ? [selectedColumn] : []}
            onSelectedColumnsChange={viewingDataSheet ? (columns) => setSelectedColumn(columns.length > 0 ? columns[columns.length - 1] : null) : undefined}
            headerRows={viewingDataSheet ? form.headerRows : []}
            onHeaderRowsChange={viewingDataSheet ? setHeaderRows : undefined}
            mappedColumns={gridMapped}
            maxHeight="min(70vh, 640px)"
          />
          {!viewingDataSheet ? (
            <div className="flex flex-wrap items-center gap-2 text-xs text-ink-2" role="status">
              {t('intake.mapper.otherSheet', { sheet: form.dataSheet })}
              <Button
                size="sm"
                variant="outline"
                data-testid="mapper-use-sheet"
                onClick={() => {
                  setSelectedColumn(null)
                  update((current) => ({ ...current, dataSheet: viewGrid.data?.sheet ?? current.dataSheet, bindings: [], headerRows: [] }))
                }}
              >
                {t('intake.mapper.useSheet')}
              </Button>
            </div>
          ) : null}
          {viewModel.truncated ? <p className="text-xs text-ink-3">{t('intake.mapper.truncated', { count: viewModel.cells.length, total: viewModel.rowCount })}</p> : null}
        </div>

        {/* Panel */}
        <div className="panel flex min-w-0 flex-col self-start" data-testid="mapper-panel">
          <Section title={t('intake.mapper.step.template')}>
            <div className="grid gap-3 sm:grid-cols-2">
              <SelectField
                label={t('intake.mapper.kind')}
                value={form.kind}
                onChange={(event) => update((current) => ({ ...initialForm(event.target.value as StatementKind, { counterpartyPartyId: '', name: current.name, dataSheet: current.dataSheet }), headerRows: current.headerRows }))}
                data-testid="mapper-kind"
                disabled={format === 'MT940'}
              >
                {R1_KINDS.map((kind) => (
                  <option key={kind} value={kind}>
                    {codeLabel('kind', kind)}
                  </option>
                ))}
              </SelectField>
              <SelectField
                label={t('intake.mapper.counterparty')}
                value={form.counterpartyPartyId}
                onChange={(event) => update((current) => ({ ...current, counterpartyPartyId: event.target.value }))}
                data-testid="mapper-counterparty"
                aria-invalid={problems.some((problem) => problem.key === 'counterparty') || undefined}
              >
                <option value="">{t('intake.mapper.counterpartyNone')}</option>
                {counterparties.map((party) => (
                  <option key={party.id} value={party.id}>
                    {partyName(party)}
                  </option>
                ))}
              </SelectField>
              <Field label={t('intake.mapper.name')} className="sm:col-span-2">
                <Input value={form.name} onChange={(event) => update((current) => ({ ...current, name: event.target.value }))} data-testid="mapper-name" aria-label={t('intake.mapper.name')} />
              </Field>
              {baseOptions.length > 0 ? (
                <SelectField
                  label={t('intake.mapper.base')}
                  className="sm:col-span-2"
                  value={form.baseTemplateId}
                  data-testid="mapper-base"
                  onChange={(event) => {
                    const base = templates.find((template) => template.id === event.target.value)
                    if (!base) {
                      update((current) => ({ ...current, baseTemplateId: '' }))
                      return
                    }
                    const resumed = formFromDsl({ ...form, baseTemplateId: base.id ?? '' }, base.dsl, dataModel)
                    setForm(resumed.form)
                    setUnresolved(resumed.unresolved)
                  }}
                >
                  <option value="">{t('intake.mapper.baseNone')}</option>
                  {baseOptions.map((template) => (
                    <option key={template.id} value={template.id}>
                      {t('intake.mapper.baseOption', { name: template.name ?? '', version: template.templateVersion ?? 1, state: t(TEMPLATE_STATE[template.state ?? 'ACTIVE'].label) })}
                    </option>
                  ))}
                </SelectField>
              ) : null}
              {unresolved.length > 0 ? (
                <p className="text-xs text-caution sm:col-span-2" role="status">
                  <TriangleAlert aria-hidden className="me-1 inline size-3.5" />
                  {t('intake.mapper.unresolved', { fields: unresolved.map(fieldLabel).join(', ') })}
                </p>
              ) : null}
            </div>
          </Section>

          {format !== 'MT940' ? (
            <>
              <Section title={t('intake.mapper.step.header')}>
                <p className="text-xs text-ink-3">{t('intake.mapper.headerHint')}</p>
                <p className="text-sm" data-testid="mapper-header-rows" data-rows={form.headerRows.map((row) => row + 1).join(',')}>
                  {form.headerRows.length > 0 ? t('intake.mapper.headerRows', { rows: form.headerRows.map((row) => row + 1).join(', ') }) : <span className="text-ink-3">{t('intake.mapper.headerNone')}</span>}
                </p>
                <div className="grid gap-3 sm:grid-cols-2">
                  <Field label={t('intake.mapper.dataFirstRow')}>
                    <Input
                      inputMode="numeric"
                      placeholder={String(dataStartRow(form) + 1)}
                      value={form.dataFirstRow}
                      onChange={(event) => update((current) => ({ ...current, dataFirstRow: event.target.value.replace(/\D/g, '') }))}
                      data-testid="mapper-data-first-row"
                      aria-label={t('intake.mapper.dataFirstRow')}
                    />
                  </Field>
                  <SelectField label={t('intake.mapper.dataEnd')} value={form.dataEnd} onChange={(event) => update((current) => ({ ...current, dataEnd: event.target.value as MapperForm['dataEnd'] }))} data-testid="mapper-data-end">
                    <option value="LAST_ROW">{t('intake.mapper.dataEnd.LAST_ROW')}</option>
                    <option value="FIRST_BLANK_ROW">{t('intake.mapper.dataEnd.FIRST_BLANK_ROW')}</option>
                  </SelectField>
                </div>
                <label className="flex items-center gap-2 text-sm">
                  <Switch checked={form.skipBlank} onCheckedChange={(checked) => update((current) => ({ ...current, skipBlank: checked }))} data-testid="mapper-skip-blank" />
                  {t('intake.mapper.skipBlank')}
                </label>
                <label className="flex items-center gap-2 text-sm">
                  <Switch checked={form.stopAtLabel} onCheckedChange={(checked) => update((current) => ({ ...current, stopAtLabel: checked, stopLabels: current.stopLabels || footer?.label || '' }))} data-testid="mapper-stop-at-label" />
                  {t('intake.mapper.stopAtLabel')}
                </label>
                {footer && !form.stopAtLabel ? <p className="text-xs text-ink-3">{t('intake.mapper.footerFound', { label: footer.label, row: footer.row + 1 })}</p> : null}
                {form.stopAtLabel ? (
                  <div className="grid gap-3 sm:grid-cols-[6rem_1fr]">
                    <Field label={t('intake.mapper.stopColumn')}>
                      <Input value={form.stopColumn} onChange={(event) => update((current) => ({ ...current, stopColumn: event.target.value.toUpperCase().replace(/[^A-Z]/g, '').slice(0, 3) }))} aria-label={t('intake.mapper.stopColumn')} />
                    </Field>
                    <Field label={t('intake.mapper.stopLabels')}>
                      <textarea
                        dir="auto"
                        rows={2}
                        value={form.stopLabels}
                        onChange={(event) => update((current) => ({ ...current, stopLabels: event.target.value }))}
                        className="rounded-md border border-input bg-surface px-2 py-1 text-sm outline-none focus-visible:ring-3 focus-visible:ring-ring/50"
                        aria-label={t('intake.mapper.stopLabels')}
                      />
                    </Field>
                  </div>
                ) : null}
              </Section>

              <Section title={t('intake.mapper.step.columns')}>
                <p className="text-xs text-ink-3">{t('intake.mapper.columnHint')}</p>
                <div className="flex flex-col gap-2 rounded-md bg-subtle p-3" data-testid="mapper-column">
                  <p className="text-sm font-medium" aria-live="polite">
                    {selectedColumn !== null ? t('intake.mapper.selectedColumn', { letter: columnLetter(selectedColumn) }) : <span className="text-ink-3">{t('intake.mapper.noColumn')}</span>}
                    {selectedColumn !== null && dataModel && form.headerRows.length > 0 ? (
                      <span className="ms-2 font-normal text-ink-2">
                        <BidiText>{headerPath(dataModel, form.headerRows, selectedColumn).join(' › ')}</BidiText>
                      </span>
                    ) : null}
                  </p>
                  <SelectField
                    label={t('intake.mapper.field')}
                    value={selectedBinding?.field ?? ''}
                    disabled={selectedColumn === null}
                    onChange={(event) => selectedColumn !== null && bind(selectedColumn, (event.target.value || null) as CanonicalField | null)}
                    data-testid="mapper-field"
                  >
                    <option value="">{t('intake.mapper.fieldNone')}</option>
                    {kindFields.map((field) => (
                      <option key={field} value={field}>
                        {fieldLabel(field)}
                      </option>
                    ))}
                  </SelectField>
                  {selectedColumn !== null && dataModel ? <ColumnSamples form={form} column={selectedColumn} model={dataModel} field={selectedBinding?.field} currency={currency} /> : null}
                </div>
                <SelectField label={t('intake.mapper.bindBy')} value={form.bindBy} onChange={(event) => update((current) => ({ ...current, bindBy: event.target.value as MapperForm['bindBy'] }))} data-testid="mapper-bind-by">
                  <option value="COLUMN">{t('intake.mapper.bindBy.COLUMN')}</option>
                  <option value="HEADER">{t('intake.mapper.bindBy.HEADER')}</option>
                </SelectField>
                <div>
                  <h3 className="mb-1 text-xs font-medium text-ink-2">{t('intake.mapper.bindings')}</h3>
                  {form.bindings.length === 0 ? (
                    <p className="text-sm text-ink-3">{t('intake.mapper.bindingsEmpty')}</p>
                  ) : (
                    <ul className="flex flex-col divide-y divide-line rounded-md border border-line" data-testid="mapper-bindings">
                      {form.bindings.map((binding) => (
                        <li key={binding.field} className="flex items-center gap-2 px-2 py-1 text-sm" data-testid={`mapper-binding-${q(binding.field)}`} data-column={columnLetter(binding.column)}>
                          <button type="button" className="w-8 rounded font-mono text-xs text-ink-2 hover:underline" onClick={() => setSelectedColumn(binding.column)}>
                            {columnLetter(binding.column)}
                          </button>
                          <span className="min-w-0 flex-1 truncate">{fieldLabel(binding.field)}</span>
                          <Button variant="ghost" size="icon-xs" aria-label={t('intake.mapper.unbind', { field: fieldLabel(binding.field) })} onClick={() => bind(binding.column, null)}>
                            <Trash2 aria-hidden />
                          </Button>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
                {form.bindings
                  .filter((binding) => CODE_VALUES[binding.field] && dataModel)
                  .map((binding) => (
                    <ValueMapEditor key={binding.field} form={form} field={binding.field} column={binding.column} model={dataModel!} onChange={(map) => update((current) => ({ ...current, valueMaps: { ...current.valueMaps, [binding.field]: map } }))} />
                  ))}
                {form.kind === 'REMITTANCE' && !form.bindings.some((binding) => binding.field === 'LINE_TYPE') ? (
                  <SelectField label={t('intake.mapper.defaults')} value={form.defaults.LINE_TYPE ?? ''} onChange={(event) => update((current) => ({ ...current, defaults: { ...current.defaults, LINE_TYPE: event.target.value } }))}>
                    {(CODE_VALUES.LINE_TYPE ?? []).map((code) => (
                      <option key={code} value={code}>
                        {tOr(`intake.lineType.${code}`, code)}
                      </option>
                    ))}
                  </SelectField>
                ) : null}
              </Section>
            </>
          ) : null}

          <Section title={t('intake.mapper.step.values')} actions={<span className="text-[11px] text-ink-3">{t('intake.mapper.detected')}</span>}>
            <div className="grid gap-3 sm:grid-cols-2">
              <SelectField
                label={t('intake.mapper.dateFormat')}
                value={form.dates}
                onChange={(event) => {
                  setTouched((current) => ({ ...current, dates: true }))
                  update((current) => ({ ...current, dates: event.target.value as DateOrder }))
                }}
                data-testid="mapper-date-format"
              >
                {DATE_ORDERS.map((order) => (
                  <option key={order} value={order}>
                    {DATE_PATTERNS[order]}
                  </option>
                ))}
              </SelectField>
              <SelectField
                label={t('intake.mapper.digitSet')}
                value={form.numbers.digits}
                onChange={(event) => {
                  setTouched((current) => ({ ...current, digits: true }))
                  update((current) => ({ ...current, numbers: { ...current.numbers, digits: event.target.value as DigitSet } }))
                }}
                data-testid="mapper-digit-set"
              >
                {DIGIT_SETS.map((digits) => (
                  <option key={digits} value={digits}>
                    {t(`intake.mapper.digit.${digits}`)}
                  </option>
                ))}
              </SelectField>
              <SelectField
                label={t('intake.mapper.decimal')}
                value={form.numbers.decimalSeparator}
                onChange={(event) => {
                  setTouched((current) => ({ ...current, decimalSeparator: true }))
                  update((current) => ({ ...current, numbers: { ...current.numbers, decimalSeparator: event.target.value as DecimalSeparator } }))
                }}
                data-testid="mapper-decimal-separator"
              >
                {DECIMALS.map((separator) => (
                  <option key={separator} value={separator}>
                    {t(`intake.mapper.decimal.${separator}`)}
                  </option>
                ))}
              </SelectField>
              <SelectField
                label={t('intake.mapper.thousands')}
                value={form.numbers.thousandsSeparator}
                onChange={(event) => {
                  setTouched((current) => ({ ...current, thousandsSeparator: true }))
                  update((current) => ({ ...current, numbers: { ...current.numbers, thousandsSeparator: event.target.value as ThousandsSeparator } }))
                }}
                data-testid="mapper-thousands-separator"
              >
                {THOUSANDS.map((separator) => (
                  <option key={separator} value={separator}>
                    {t(`intake.mapper.thousands.${separator}`)}
                  </option>
                ))}
              </SelectField>
              <SelectField
                label={t('intake.mapper.sign')}
                value={form.numbers.sign}
                onChange={(event) => {
                  setTouched((current) => ({ ...current, sign: true }))
                  update((current) => ({ ...current, numbers: { ...current.numbers, sign: event.target.value as SignConvention } }))
                }}
                data-testid="mapper-sign-convention"
              >
                {SIGNS.map((sign) => (
                  <option key={sign} value={sign}>
                    {t(`intake.mapper.sign.${sign}`)}
                  </option>
                ))}
              </SelectField>
              <Field label={t('intake.mapper.currency')}>
                <Input
                  value={form.currency}
                  maxLength={3}
                  placeholder={DEFAULT_CURRENCY}
                  onChange={(event) => update((current) => ({ ...current, currency: event.target.value.toUpperCase() }))}
                  data-testid="mapper-currency"
                  aria-label={t('intake.mapper.currency')}
                />
              </Field>
            </div>
          </Section>

          {format !== 'MT940' && isR1Kind(form.kind) ? (
            <Section title={t('intake.mapper.step.summary')}>
              <p className="text-xs text-ink-3">{t('intake.mapper.summaryHint')}</p>
              {format === 'XLSX' && sheets.length > 0 ? (
                <SelectField label={t('intake.mapper.summarySheet')} value={form.summarySheet} onChange={(event) => update((current) => ({ ...current, summarySheet: event.target.value }))} data-testid="mapper-summary-sheet">
                  <option value="">{t('intake.mapper.summarySheetData')}</option>
                  {sheets.map((sheet) => (
                    <option key={sheet.name} value={sheet.name}>
                      {sheet.name}
                    </option>
                  ))}
                </SelectField>
              ) : null}
              <div className="flex flex-col gap-2">
                {SUMMARY_KEYS[form.kind].primary.map((key) => (
                  <SummaryRow key={key} summaryKey={key} form={form} update={update} model={summaryModel} />
                ))}
              </div>
              <details className="group">
                <summary className="cursor-pointer text-xs font-medium text-ink-2">{t('intake.mapper.summaryMore')}</summary>
                <div className="mt-2 flex flex-col gap-2">
                  {SUMMARY_KEYS[form.kind].more.map((key) => (
                    <SummaryRow key={key} summaryKey={key} form={form} update={update} model={summaryModel} />
                  ))}
                </div>
              </details>
            </Section>
          ) : null}

          <Section
            title={t('intake.mapper.step.check')}
            actions={
              <label className="flex items-center gap-2 text-xs text-ink-2" title={t('intake.mapper.liveHint')}>
                <Switch checked={live} onCheckedChange={setLive} data-testid="mapper-live" aria-describedby="mapper-live-hint" />
                {t('intake.mapper.live')}
                <span id="mapper-live-hint" className="sr-only">
                  {t('intake.mapper.liveHint')}
                </span>
              </label>
            }
          >
            {problems.length > 0 ? (
              <div data-testid="mapper-problems">
                <h3 className="mb-1 text-xs font-medium text-ink-2">{t('intake.mapper.problems')}</h3>
                <ul className="flex flex-col gap-1 text-sm">
                  {problems.map((problem) => (
                    <li key={problem.key} className="flex items-start gap-1.5" data-problem={problem.key}>
                      <TriangleAlert aria-hidden className="mt-0.5 size-3.5 shrink-0 text-caution" />
                      {problem.message}
                    </li>
                  ))}
                </ul>
              </div>
            ) : (
              <p className="flex items-center gap-1.5 text-sm text-ink-2">
                <CircleCheck aria-hidden className="size-4 text-money" />
                {t('intake.mapper.ready')}
              </p>
            )}
            {warnings.map((warning) => (
              <p key={warning} className="text-xs text-caution">
                {warning}
              </p>
            ))}
            <div className="flex flex-wrap items-center gap-2">
              <Button variant="outline" onClick={() => runCheck(form)} disabled={!canAuthor || problems.length > 0} data-testid="mapper-check">
                {pending > 0 ? <Spinner /> : <Play aria-hidden />}
                {pending > 0 ? t('intake.mapper.checking') : t('intake.mapper.check')}
              </Button>
              <StatusChip {...statusChipProps(ORACLE_VERDICT, verdict)} size="md" data-testid="mapper-oracle" aria-live="polite" />
              {result?.template ? (
                <span className="text-xs text-ink-3" data-testid="mapper-draft">
                  {t('intake.mapper.draftSaved', { version: result.template.templateVersion ?? 1 })}
                </span>
              ) : null}
            </div>
            {result && !fresh && !activated ? <p className="text-xs text-caution">{t('intake.mapper.stale')}</p> : null}
            {checkError ? <ProblemAlert error={checkError} /> : null}
            {result?.preview ? <PreviewResult result={result} currency={currency} /> : null}
            <div className="flex flex-col gap-2 border-t border-line pt-3">
              <div className="flex flex-wrap items-center gap-2">
                <Button onClick={() => result?.template && activate.mutate(result.template)} disabled={!canActivateNow || activate.isPending} data-testid="mapper-activate">
                  {activate.isPending ? <Spinner /> : <Zap aria-hidden />}
                  {activate.isPending ? t('intake.mapper.activating') : t('intake.mapper.activate')}
                </Button>
                {verdict === 'SPOT_CHECK_REQUIRED' && fresh && !spotCheckPassed && result?.template?.id ? (
                  <Button variant="outline" onClick={() => spotCheck.mutate(result.template!.id!)} disabled={spotCheck.isPending} data-testid="mapper-spot-check">
                    <ShieldCheck aria-hidden />
                    {t('intake.mapper.spotCheck')}
                  </Button>
                ) : null}
              </div>
              <p className="text-xs text-ink-3">{verdict === 'SPOT_CHECK_REQUIRED' ? t('intake.mapper.spotCheckHint') : t('intake.mapper.activateHint')}</p>
              {activated ? (
                <div className="flex flex-wrap items-center gap-2 text-sm" role="status" data-testid="mapper-activated">
                  <StatusChip {...statusChipProps(TEMPLATE_STATE, activated.state)} />
                  {afterState ? (
                    <span className="inline-flex items-center gap-1.5">
                      {t('intake.mapper.after.progress', { state: '' })}
                      <StatusChip {...statusChipProps(FILE_STATE, afterState)} data-testid="mapper-file-state" />
                    </span>
                  ) : null}
                  {statementId ? (
                    <Button asChild size="sm" variant="outline">
                      <Link to={`/app/statements/${statementId}`} data-testid="mapper-open-statement">
                        {t('intake.mapper.goStatement')}
                      </Link>
                    </Button>
                  ) : null}
                </div>
              ) : null}
            </div>
          </Section>
        </div>
      </div>
    </div>
  )
}

/** The zero-based column of a cell reference such as G1; null when there is none. */
function columnOf(cell: string | undefined): number | null {
  const letters = /^[A-Z]+/.exec(cell ?? '')?.[0]
  return letters ? [...letters].reduce((sum, letter) => sum * 26 + letter.charCodeAt(0) - 64, 0) - 1 : null
}

function cellRefText(model: NonNullable<ReturnType<typeof toGridModel>>, row: number, col: number): string {
  return valueAt(model, cellRefOf(row, col))
}

/** The first values of the selected column, and what the parser makes of each with the current settings. */
function ColumnSamples({ form, column, model, field, currency }: { form: MapperForm; column: number; model: ReturnType<typeof toGridModel>; field: CanonicalField | undefined; currency: string }) {
  const samples = columnSamples(model, column, dataStartRow(form), 4)
  if (samples.length === 0) return null
  const type = field ? FIELD_SPECS[field].type : null
  return (
    <div>
      <h3 className="mb-1 text-[11px] font-medium text-ink-3">{t('intake.mapper.samples')}</h3>
      <ul className="flex flex-col gap-0.5 text-xs" data-testid="mapper-samples">
        {samples.map((sample) => {
          const minor = type === 'AMOUNT' ? readAmount(sample.text, form.numbers) : null
          return (
            <li key={sample.row} className="flex items-center gap-2">
              <span className="w-8 shrink-0 text-end text-ink-3 tabular-nums">{sample.row + 1}</span>
              <BidiText className="min-w-0 truncate font-mono">{sample.text}</BidiText>
              {type === 'AMOUNT' ? (
                minor !== null ? (
                  <span className="ms-auto shrink-0 text-ink-2">
                    {t('intake.mapper.sampleRead')} <Money minor={minor} currency={currency} showCurrency={false} />
                  </span>
                ) : (
                  <span className="ms-auto shrink-0 text-negative">{t('intake.mapper.sampleUnreadable')}</span>
                )
              ) : null}
            </li>
          )
        })}
      </ul>
    </div>
  )
}

/** Printed values of a code column (statuses, decisions) mapped to their codes. */
function ValueMapEditor({
  form,
  field,
  column,
  model,
  onChange,
}: {
  form: MapperForm
  field: CanonicalField
  column: number
  model: ReturnType<typeof toGridModel>
  onChange: (map: Record<string, string>) => void
}) {
  const exclude = new Set(form.headerRows.map((row) => normalizeForMatch(valueAt(model, cellRefOf(row, column)))))
  const values = distinctValues(model, column, dataStartRow(form), exclude).slice(0, 30)
  const map = form.valueMaps[field] ?? {}
  const codes = CODE_VALUES[field] ?? []
  if (values.length === 0) return null
  return (
    <fieldset className="flex flex-col gap-1.5 rounded-md border border-line p-3" data-testid={`mapper-value-map-${q(field)}`}>
      <legend className="px-1 text-xs font-medium text-ink-2">{t('intake.mapper.valueMap', { field: fieldLabel(field) })}</legend>
      <p className="text-[11px] text-ink-3">{t('intake.mapper.valueMapHint')}</p>
      {values.map(({ value, count }) => {
        const implicit = codes.includes(value.trim().toUpperCase().replace(/[\s-]+/g, '_')) ? value.trim().toUpperCase().replace(/[\s-]+/g, '_') : ''
        return (
          <div key={value} className="grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)] items-center gap-2 text-sm">
            <span className="flex min-w-0 items-center gap-1.5">
              <BidiText className="truncate">{value}</BidiText>
              <span className="text-[11px] text-ink-3 tabular-nums">×{count}</span>
            </span>
            <NativeSelect
              aria-label={t('intake.mapper.valueMap', { field: value })}
              value={map[value] ?? implicit}
              onChange={(event) => {
                const next = { ...map }
                if (event.target.value) next[value] = event.target.value
                else delete next[value]
                onChange(next)
              }}
            >
              <option value="">{t('intake.mapper.valueMapUnset')}</option>
              {codes.map((code) => (
                <option key={code} value={code}>
                  {code}
                </option>
              ))}
            </NativeSelect>
          </div>
        )
      })}
    </fieldset>
  )
}

/** Where one statement value or declared total is read from, with the value it reads now. */
function SummaryRow({
  summaryKey,
  form,
  update,
  model,
}: {
  summaryKey: SummaryKey
  form: MapperForm
  update: (change: (current: MapperForm) => MapperForm) => void
  model: ReturnType<typeof toGridModel> | undefined
}) {
  const source: SummarySource = form.summary[summaryKey] ?? emptySource('CELL')
  const label = summaryLabel(summaryKey)
  const set = (patch: Partial<SummarySource>) => update((current) => ({ ...current, summary: { ...current.summary, [summaryKey]: { ...(current.summary[summaryKey] ?? emptySource('CELL')), ...patch } } }))
  const testKey = q(summaryKey)
  let preview = ''
  if (source.source === 'CELL' || source.source === 'DATE_RANGE_CELL') preview = valueAt(model, source.cell.trim().toUpperCase())
  else if (source.source === 'LABELED_VALUE' && model) {
    for (let row = 0; row < model.cells.length; row++) {
      if (source.label.trim() && normalizeForMatch(valueAt(model, `${source.labelColumn}${row + 1}`)) === normalizeForMatch(source.label)) {
        preview = valueAt(model, `${source.valueColumn}${row + 1}`)
        break
      }
    }
  } else if (source.source === 'CONSTANT') preview = source.value
  return (
    <div className="grid grid-cols-[minmax(0,8rem)_minmax(0,7.5rem)_minmax(0,1fr)] items-center gap-2" data-testid={`mapper-summary-row-${testKey}`}>
      <span className="truncate text-sm text-ink-2" id={`mapper-summary-label-${testKey}`}>
        {label}
      </span>
      <NativeSelect aria-label={t('intake.mapper.summarySource', { field: label })} value={source.source} onChange={(event) => set({ source: event.target.value as SourceKind })} data-testid={`mapper-summary-source-${testKey}`}>
        {SOURCE_KINDS.map((kind) => (
          <option key={kind} value={kind}>
            {t(`intake.source.${kind}`)}
          </option>
        ))}
      </NativeSelect>
      <div className="flex min-w-0 items-center gap-2">
        {source.source === 'CELL' || source.source === 'DATE_RANGE_CELL' ? (
          <>
            <Input
              className="h-8 w-20 font-mono uppercase"
              value={source.cell}
              placeholder="B1"
              aria-label={t('intake.mapper.summaryCell', { field: label })}
              aria-invalid={!!source.cell && !/^[A-Za-z]{1,3}[1-9][0-9]*$/.test(source.cell.trim()) ? true : undefined}
              onChange={(event) => set({ cell: event.target.value.toUpperCase().trim() })}
              data-testid={`mapper-summary-${testKey}`}
            />
            {source.source === 'DATE_RANGE_CELL' ? (
              <NativeSelect aria-label={t('intake.mapper.summaryPart')} value={source.part} onChange={(event) => set({ part: event.target.value as SummarySource['part'] })} className="w-20">
                <option value="FIRST">{t('intake.mapper.part.FIRST')}</option>
                <option value="SECOND">{t('intake.mapper.part.SECOND')}</option>
              </NativeSelect>
            ) : null}
          </>
        ) : null}
        {source.source === 'LABELED_VALUE' ? (
          <>
            <Input className="h-8 min-w-0 flex-1" dir="auto" value={source.label} aria-label={t('intake.mapper.summaryLabel')} onChange={(event) => set({ label: event.target.value })} data-testid={`mapper-summary-${testKey}`} />
            <Input className="h-8 w-12 font-mono" value={source.labelColumn} aria-label={t('intake.mapper.summaryLabelColumn')} onChange={(event) => set({ labelColumn: event.target.value.toUpperCase().replace(/[^A-Z]/g, '') })} />
            <Input className="h-8 w-12 font-mono" value={source.valueColumn} aria-label={t('intake.mapper.summaryValueColumn')} onChange={(event) => set({ valueColumn: event.target.value.toUpperCase().replace(/[^A-Z]/g, '') })} />
          </>
        ) : null}
        {source.source === 'DATA_COLUMN' ? (
          <>
            <Input className="h-8 w-14 font-mono" value={source.column} aria-label={t('intake.mapper.summaryColumn')} onChange={(event) => set({ column: event.target.value.toUpperCase().replace(/[^A-Z]/g, '') })} data-testid={`mapper-summary-${testKey}`} />
            <NativeSelect aria-label={t('intake.mapper.summaryPick')} value={source.pick} onChange={(event) => set({ pick: event.target.value as SummarySource['pick'] })}>
              {(['FIRST', 'LAST', 'MIN', 'MAX'] as const).map((pick) => (
                <option key={pick} value={pick}>
                  {t(`intake.mapper.pick.${pick}`)}
                </option>
              ))}
            </NativeSelect>
          </>
        ) : null}
        {source.source === 'FILE_NAME' ? (
          <NativeSelect aria-label={t('intake.mapper.fileNamePart')} value={source.fileNamePart} onChange={(event) => set({ fileNamePart: event.target.value as SummarySource['fileNamePart'] })}>
            {(['STEM', 'MONTH_START', 'MONTH_END', 'DATE'] as const).map((part) => (
              <option key={part} value={part}>
                {t(`intake.mapper.fileName.${part}`)}
              </option>
            ))}
          </NativeSelect>
        ) : null}
        {source.source === 'CONSTANT' ? <Input className="h-8 min-w-0 flex-1" dir="auto" value={source.value} aria-label={t('intake.mapper.constant')} onChange={(event) => set({ value: event.target.value })} data-testid={`mapper-summary-${testKey}`} /> : null}
        {preview ? (
          <BidiText className="min-w-0 truncate text-xs text-ink-2" data-testid={`mapper-summary-value-${testKey}`}>
            = {preview}
          </BidiText>
        ) : null}
      </div>
    </div>
  )
}

/** The preview of a check: header values, the oracle's totals, sample lines and row errors. */
function PreviewResult({ result, currency }: { result: CheckResult; currency: string }) {
  const preview = result.preview!
  const header = preview.header
  const totals = preview.oracle?.totals ?? []
  const lines = preview.sampleLines ?? []
  const errors = preview.errors ?? []
  return (
    <div className="flex flex-col gap-3" data-testid="mapper-preview" data-outcome={preview.outcome}>
      {header ? (
        <dl className="grid grid-cols-2 gap-x-3 gap-y-1 text-sm">
          <dt className="text-ink-3">{t('intake.mapper.header.ref')}</dt>
          <dd>
            <CodeId value={header.statementKey ?? header.statementRef ?? '—'} />
          </dd>
          <dt className="text-ink-3">{t('intake.mapper.header.period')}</dt>
          <dd>
            <BusinessDate value={header.periodStart} /> – <BusinessDate value={header.periodEnd} />
          </dd>
          <dt className="text-ink-3">{t('intake.mapper.header.lines')}</dt>
          <dd>
            <Num value={preview.rowCount ?? header.lineCount} />
          </dd>
          <dt className="text-ink-3">{t('intake.mapper.header.net')}</dt>
          <dd className="flex flex-wrap gap-1">
            {header.declaredNetMinor !== undefined ? <Money minor={header.declaredNetMinor} currency={header.currency ?? currency} /> : '—'}
            <span className="text-ink-3">/</span>
            {header.computedNetMinor !== undefined ? <Money minor={header.computedNetMinor} currency={header.currency ?? currency} /> : '—'}
          </dd>
        </dl>
      ) : null}
      <TotalsTable totals={totals} currency={header?.currency ?? currency} testId="mapper-totals" />
      {(preview.warnings ?? []).length > 0 ? (
        <ul className="text-xs text-caution">
          {(preview.warnings ?? []).map((warning) => (
            <li key={warning}>{warning}</li>
          ))}
        </ul>
      ) : null}
      <div>
        <h3 className="mb-1 text-xs font-medium text-ink-2">{t('intake.mapper.preview.lines')}</h3>
        {lines.length === 0 ? (
          <p className="text-sm text-ink-3">{t('intake.mapper.preview.noLines')}</p>
        ) : (
          <div tabIndex={0} role="region" aria-label={t('intake.mapper.preview.lines')} className="scroll-thin max-h-64 overflow-auto rounded-md border border-line">
            <table className="w-full text-xs" data-testid="mapper-sample-lines">
              <thead className="sticky top-0 bg-subtle text-ink-3">
                <tr>
                  <th scope="col" className="px-2 py-1 text-end font-medium">
                    {t('intake.mapper.col.row')}
                  </th>
                  <th scope="col" className="px-2 py-1 text-start font-medium">
                    {t('intake.mapper.col.type')}
                  </th>
                  <th scope="col" className="px-2 py-1 text-start font-medium">
                    {t('intake.mapper.col.awb')}
                  </th>
                  <th scope="col" className="px-2 py-1 text-start font-medium">
                    {t('intake.mapper.col.date')}
                  </th>
                  <th scope="col" className="px-2 py-1 text-end font-medium">
                    {t('intake.mapper.col.amount')}
                  </th>
                </tr>
              </thead>
              <tbody>
                {lines.map((line, index) => (
                  <tr key={line.lineKey ?? index} className="border-t border-line">
                    <td className="px-2 py-1 text-end text-ink-3 tabular-nums">{line.sourceRow ?? line.lineNo}</td>
                    <td className="px-2 py-1">{line.lineType ? tOr(`intake.lineType.${line.lineType}`, line.lineType) : '—'}</td>
                    <td className="px-2 py-1">
                      <BidiText className="font-mono">{line.awb ?? line.reference ?? '—'}</BidiText>
                    </td>
                    <td className="px-2 py-1">
                      <BusinessDate value={line.txnDate ?? line.valueDate} />
                    </td>
                    <td className="px-2 py-1 text-end">{line.amountMinor !== undefined ? <Money minor={line.amountMinor} currency={line.currency ?? currency} showCurrency={false} /> : '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
      {errors.length > 0 ? (
        <div data-testid="mapper-row-errors">
          <h3 className="mb-1 text-xs font-medium text-negative">{t('intake.mapper.preview.errors', { count: preview.errorCount ?? errors.length })}</h3>
          <ul className="flex flex-col gap-0.5 text-xs">
            {errors.slice(0, 20).map((error, index) => (
              <li key={`${error.row}-${index}`} className="flex gap-2">
                <span className="w-10 shrink-0 text-end text-ink-3 tabular-nums">{error.row}</span>
                <span className="w-24 shrink-0 truncate text-ink-2">{error.field ? fieldLabel(error.field) : (error.column ?? '')}</span>
                <BidiText className="min-w-0">{error.message}</BidiText>
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </div>
  )
}
