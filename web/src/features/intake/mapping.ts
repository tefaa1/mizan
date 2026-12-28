import type { CanonicalField, DeclaredTotal, FileFormat, ImportTemplate, Party, StatementKind, TemplateDsl, TemplateMappingRequest } from '@/features/intake/api'
import { DEFAULT_NUMBER_FORMAT, type DateOrder, detectDateOrder, detectNumberFormat, type NumberFormat } from '@/features/intake/detect'
import {
  columnIndex,
  columnLetter,
  columnSamples,
  findColumnByHeader,
  type GridModel,
  headerPath,
  isCellRef,
  normalizeForMatch,
} from '@/features/intake/grid-model'
import { type MessageKey, t } from '@/i18n'

/**
 * The template mapper's model (docs/spec/intake.md section 6): the form a person fills on screen 8, the DSL document
 * it becomes, the kind rules checked before anything is sent (TemplateDslRules), and the way back from a saved DSL
 * to the form (drafts and the template a new version starts from).
 *
 * Wire format: the backend's Jackson names for the DSL unions are CELL, LABELED_VALUE, DATA_COLUMN, DATE_RANGE_CELL,
 * FILE_NAME, CONSTANT, ENTITY_OPENING_DATE (`source`) and SKIP_BLANK, SKIP_LABEL, STOP_AT_LABEL (`filter`). The
 * generated OpenAPI types name them after the Java classes ("ValueSourceCell", "RowFilterSkipBlank"), a springdoc
 * artifact; `toApiDsl` and `fromApiDsl` are the only places that cross between the two.
 */

export type ValueType = 'TEXT' | 'CODE' | 'DATE' | 'AMOUNT' | 'DECIMAL' | 'INTEGER'
export type R1Kind = 'REMITTANCE' | 'BANK' | 'COURIER_RESPONSE' | 'OPENING_TB' | 'OPENING_ITEMS'

const REM: R1Kind = 'REMITTANCE'
const BANK: R1Kind = 'BANK'
const RESP: R1Kind = 'COURIER_RESPONSE'
const TB: R1Kind = 'OPENING_TB'
const ITEMS: R1Kind = 'OPENING_ITEMS'

/** Line fields (CanonicalField.java) with their value type and the kinds that bind them, in the order the picker lists them. */
export const FIELD_SPECS: Readonly<Record<CanonicalField, { type: ValueType; kinds: readonly R1Kind[] }>> = {
  AWB: { type: 'TEXT', kinds: [REM, RESP, ITEMS] },
  ORDER_NUMBER: { type: 'TEXT', kinds: [REM, ITEMS] },
  EVENT_DATE: { type: 'DATE', kinds: [REM] },
  STATUS: { type: 'CODE', kinds: [REM] },
  RETURN_REASON: { type: 'CODE', kinds: [REM] },
  COD_AMOUNT: { type: 'AMOUNT', kinds: [REM] },
  DELIVERY_FEE: { type: 'AMOUNT', kinds: [REM] },
  COD_FEE: { type: 'AMOUNT', kinds: [REM] },
  RETURN_FEE: { type: 'AMOUNT', kinds: [REM] },
  REFUSAL_FEE: { type: 'AMOUNT', kinds: [REM] },
  WEIGHT_SURCHARGE: { type: 'AMOUNT', kinds: [REM] },
  OTHER_FEE: { type: 'AMOUNT', kinds: [REM] },
  VAT: { type: 'AMOUNT', kinds: [REM] },
  NET_AMOUNT: { type: 'AMOUNT', kinds: [REM] },
  WEIGHT: { type: 'DECIMAL', kinds: [REM] },
  ZONE: { type: 'TEXT', kinds: [REM] },
  CARRIER_CODE: { type: 'CODE', kinds: [REM] },
  LINE_TYPE: { type: 'CODE', kinds: [REM] },
  ADJUSTMENT_KIND: { type: 'CODE', kinds: [REM] },
  OPEN_ITEM_KEY: { type: 'TEXT', kinds: [REM, ITEMS] },
  BOOKING_DATE: { type: 'DATE', kinds: [BANK] },
  VALUE_DATE: { type: 'DATE', kinds: [BANK] },
  AMOUNT: { type: 'AMOUNT', kinds: [BANK, ITEMS] },
  DEBIT: { type: 'AMOUNT', kinds: [BANK, TB] },
  CREDIT: { type: 'AMOUNT', kinds: [BANK, TB] },
  BALANCE_AFTER: { type: 'AMOUNT', kinds: [BANK] },
  BANK_REFERENCE: { type: 'TEXT', kinds: [BANK] },
  TRANSACTION_CODE: { type: 'CODE', kinds: [BANK] },
  REFERENCE: { type: 'TEXT', kinds: [REM, BANK] },
  DESCRIPTION: { type: 'TEXT', kinds: [REM, BANK, RESP] },
  CURRENCY: { type: 'CODE', kinds: [REM, BANK, RESP, TB, ITEMS] },
  TICKET: { type: 'TEXT', kinds: [RESP] },
  CLAIM_NUMBER: { type: 'TEXT', kinds: [RESP] },
  DECISION: { type: 'CODE', kinds: [RESP] },
  REASON_CODE: { type: 'CODE', kinds: [RESP] },
  CLAIMED_AMOUNT: { type: 'AMOUNT', kinds: [RESP] },
  ACCEPTED_AMOUNT: { type: 'AMOUNT', kinds: [RESP] },
  RESPONSE_DATE: { type: 'DATE', kinds: [RESP] },
  ACCOUNT_CODE: { type: 'CODE', kinds: [TB, ITEMS] },
  ACCOUNT_NAME: { type: 'TEXT', kinds: [TB] },
  ITEM_TYPE: { type: 'CODE', kinds: [ITEMS] },
  PROVIDER_CODE: { type: 'CODE', kinds: [ITEMS] },
  ITEM_STATEMENT_REF: { type: 'TEXT', kinds: [ITEMS] },
  ITEM_PERIOD_START: { type: 'DATE', kinds: [ITEMS] },
  ITEM_PERIOD_END: { type: 'DATE', kinds: [ITEMS] },
  ITEM_DATE: { type: 'DATE', kinds: [ITEMS] },
  MONEY_ACCOUNT_CODE: { type: 'CODE', kinds: [ITEMS] },
  BANK_NAME: { type: 'TEXT', kinds: [ITEMS] },
  // R2 kinds: the mapper binds only the five R1 kinds (r2-lane-com-notes), so the R2 fields list no R1 kind
  ORIGINAL_AMOUNT: { type: 'AMOUNT', kinds: [] },
  ORIGINAL_CURRENCY: { type: 'CODE', kinds: [] },
  DENOMINATION: { type: 'INTEGER', kinds: [] },
  QUANTITY: { type: 'INTEGER', kinds: [] },
  COUNTED_AT: { type: 'TEXT', kinds: [] },
  COST_CENTER: { type: 'TEXT', kinds: [] },
  HEADCOUNT: { type: 'INTEGER', kinds: [] },
  GROSS_AMOUNT: { type: 'AMOUNT', kinds: [] },
  EMPLOYEE_SI: { type: 'AMOUNT', kinds: [] },
  EMPLOYER_SI: { type: 'AMOUNT', kinds: [] },
  SALARY_TAX: { type: 'AMOUNT', kinds: [] },
  PAY_DATE: { type: 'DATE', kinds: [] },
  STATUS_TEXT: { type: 'TEXT', kinds: [] },
  SKU: { type: 'TEXT', kinds: [] },
  LOCATION: { type: 'TEXT', kinds: [] },
  QTY_ON_HAND: { type: 'INTEGER', kinds: [] },
  DOCUMENT_UUID: { type: 'TEXT', kinds: [] },
  DOCUMENT_NUMBER: { type: 'TEXT', kinds: [] },
  ISSUED_AT: { type: 'TEXT', kinds: [] },
  DOCUMENT_TYPE: { type: 'CODE', kinds: [] },
  TOTAL_AMOUNT: { type: 'AMOUNT', kinds: [] },
  PLATFORM: { type: 'CODE', kinds: [] },
  CAMPAIGN: { type: 'TEXT', kinds: [] },
  CHANNEL: { type: 'CODE', kinds: [] },
  TRANSACTION_REF: { type: 'TEXT', kinds: [] },
  PARENT_TRANSACTION_REF: { type: 'TEXT', kinds: [] },
  CASE_REF: { type: 'TEXT', kinds: [] },
  FEE_TYPE: { type: 'CODE', kinds: [] },
  FEE_AMOUNT: { type: 'AMOUNT', kinds: [] },
  FEE_VAT: { type: 'AMOUNT', kinds: [] },
  PAYOUT_REF: { type: 'TEXT', kinds: [] },
  ORDER_LINE_NO: { type: 'INTEGER', kinds: [] },
}

export const ALL_FIELDS = Object.keys(FIELD_SPECS) as CanonicalField[]

export function isR1Kind(kind: string | null | undefined): kind is R1Kind {
  return kind === REM || kind === BANK || kind === RESP || kind === TB || kind === ITEMS
}

export function fieldsFor(kind: StatementKind): CanonicalField[] {
  return isR1Kind(kind) ? ALL_FIELDS.filter((field) => FIELD_SPECS[field].kinds.includes(kind)) : []
}

/** The codes a value map may name, for the code fields with a closed vocabulary (TemplateDslRules.checkCode). */
export const CODE_VALUES: Partial<Record<CanonicalField, readonly string[]>> = {
  STATUS: ['DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED', 'RETURNED_REFUSED', 'RETURNED_UNREACHABLE', 'EXCHANGE', 'RETURN_PICKUP', 'CASH_COLLECTION', 'LOST'],
  RETURN_REASON: ['REFUSED', 'UNREACHABLE'],
  ADJUSTMENT_KIND: ['CLAIM_RECOVERY', 'PROVIDER_AP_OFFSET', 'OTHER'],
  LINE_TYPE: ['PARCEL', 'ADJUSTMENT'],
  DECISION: ['ACCEPTED', 'REJECTED'],
  ITEM_TYPE: ['PENDING_COD', 'REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE', 'BANK_BALANCE'],
}

export type StatementField =
  | 'STATEMENT_REF'
  | 'STATEMENT_DATE'
  | 'PERIOD_START'
  | 'PERIOD_END'
  | 'ACCOUNT_REF'
  | 'CURRENCY'
  | 'OPENING_BALANCE'
  | 'CLOSING_BALANCE'
  | 'COUNTERPARTY_CODE'

export type SummaryKey = StatementField | DeclaredTotal

const STATEMENT_FIELD_TYPES: Record<StatementField, ValueType> = {
  STATEMENT_REF: 'TEXT',
  STATEMENT_DATE: 'DATE',
  PERIOD_START: 'DATE',
  PERIOD_END: 'DATE',
  ACCOUNT_REF: 'TEXT',
  CURRENCY: 'CODE',
  OPENING_BALANCE: 'AMOUNT',
  CLOSING_BALANCE: 'AMOUNT',
  COUNTERPARTY_CODE: 'CODE',
}

export function isStatementField(key: string): key is StatementField {
  return Object.hasOwn(STATEMENT_FIELD_TYPES, key)
}

export function summaryValueType(key: SummaryKey): ValueType {
  if (isStatementField(key)) return STATEMENT_FIELD_TYPES[key]
  return key === 'LINE_COUNT' ? 'INTEGER' : 'AMOUNT'
}

/** Statement values and declared totals per kind: `primary` are listed up front, `more` behind a disclosure. */
export const SUMMARY_KEYS: Readonly<Record<R1Kind, { primary: readonly SummaryKey[]; more: readonly SummaryKey[] }>> = {
  REMITTANCE: {
    primary: ['STATEMENT_REF', 'STATEMENT_DATE', 'PERIOD_START', 'PERIOD_END', 'LINE_COUNT', 'COD_TOTAL', 'FEES_TOTAL', 'VAT_TOTAL', 'NET_TOTAL'],
    more: ['DELIVERY_FEE_TOTAL', 'COD_FEE_TOTAL', 'RETURN_FEE_TOTAL', 'REFUSAL_FEE_TOTAL', 'WEIGHT_SURCHARGE_TOTAL', 'OTHER_FEE_TOTAL', 'CURRENCY', 'COUNTERPARTY_CODE'],
  },
  BANK: {
    primary: ['ACCOUNT_REF', 'STATEMENT_REF', 'PERIOD_START', 'PERIOD_END', 'OPENING_BALANCE', 'CLOSING_BALANCE', 'LINE_COUNT', 'DEBIT_TOTAL', 'CREDIT_TOTAL'],
    more: ['STATEMENT_DATE', 'CURRENCY'],
  },
  COURIER_RESPONSE: {
    primary: ['STATEMENT_REF', 'STATEMENT_DATE', 'LINE_COUNT', 'CLAIMED_TOTAL', 'ACCEPTED_TOTAL'],
    more: ['PERIOD_START', 'PERIOD_END', 'CURRENCY', 'COUNTERPARTY_CODE'],
  },
  OPENING_TB: { primary: ['STATEMENT_REF', 'STATEMENT_DATE', 'LINE_COUNT', 'DEBIT_TOTAL', 'CREDIT_TOTAL'], more: ['PERIOD_START', 'PERIOD_END', 'CURRENCY'] },
  OPENING_ITEMS: { primary: ['STATEMENT_REF', 'STATEMENT_DATE', 'LINE_COUNT'], more: ['PERIOD_START', 'PERIOD_END', 'CURRENCY'] },
}

export function summaryKeysFor(kind: StatementKind): SummaryKey[] {
  if (!isR1Kind(kind)) return []
  return [...SUMMARY_KEYS[kind].primary, ...SUMMARY_KEYS[kind].more]
}

// ---------------------------------------------------------------------------------------------------------------
// Wire DSL

export type WireValueSource =
  | { source: 'CELL'; sheet?: string; cell: string }
  | { source: 'DATE_RANGE_CELL'; sheet?: string; cell: string; part: 'FIRST' | 'SECOND' }
  | { source: 'LABELED_VALUE'; sheet?: string; labelColumn: string; label: string; valueColumn: string }
  | { source: 'DATA_COLUMN'; field?: CanonicalField; header?: string[]; column?: string; pick: 'FIRST' | 'LAST' | 'MIN' | 'MAX' }
  | { source: 'FILE_NAME'; part: 'STEM' | 'MONTH_START' | 'MONTH_END' | 'DATE' }
  | { source: 'CONSTANT'; value: string }
  | { source: 'ENTITY_OPENING_DATE' }

export type WireRowFilter = { filter: 'SKIP_BLANK' } | { filter: 'SKIP_LABEL' | 'STOP_AT_LABEL'; column: string; labels: string[] }

export type WireColumnBinding = { field: CanonicalField; column?: string; header?: string[]; optional?: boolean }

export type WireDsl = Omit<TemplateDsl, 'rowFilters' | 'statement' | 'totals' | 'columns'> & {
  columns?: WireColumnBinding[]
  rowFilters?: WireRowFilter[]
  statement?: Record<string, WireValueSource>
  totals?: Record<string, WireValueSource>
}

/** The DSL as the API types it (see the note at the top about the union discriminators). */
export function toApiDsl(dsl: WireDsl): TemplateDsl {
  return dsl as unknown as TemplateDsl
}

export function fromApiDsl(dsl: TemplateDsl | null | undefined): WireDsl {
  return (dsl ?? {}) as unknown as WireDsl
}

// ---------------------------------------------------------------------------------------------------------------
// Form

export type SourceKind = WireValueSource['source']

export const SOURCE_KINDS: readonly SourceKind[] = ['CELL', 'LABELED_VALUE', 'DATE_RANGE_CELL', 'DATA_COLUMN', 'FILE_NAME', 'CONSTANT', 'ENTITY_OPENING_DATE']

export type SummarySource = {
  source: SourceKind
  /** CELL, DATE_RANGE_CELL: an A1 reference on the summary sheet. */
  cell: string
  part: 'FIRST' | 'SECOND'
  label: string
  labelColumn: string
  valueColumn: string
  /** DATA_COLUMN: a column letter of the data sheet. */
  column: string
  pick: 'FIRST' | 'LAST' | 'MIN' | 'MAX'
  fileNamePart: 'STEM' | 'MONTH_START' | 'MONTH_END' | 'DATE'
  value: string
}

export function emptySource(source: SourceKind = 'CELL'): SummarySource {
  return { source, cell: '', part: 'FIRST', label: '', labelColumn: 'A', valueColumn: 'B', column: 'A', pick: 'FIRST', fileNamePart: 'STEM', value: '' }
}

export type Binding = { field: CanonicalField; column: number }

export type MapperForm = {
  kind: StatementKind
  counterpartyPartyId: string
  name: string
  /** '' starts a new template family; else the ACTIVE template this mapping becomes the next version of. */
  baseTemplateId: string
  /** XLSX: the sheet with the lines ('' for CSV). */
  dataSheet: string
  /** 0-based grid rows (Excel row = index + 1), one or two adjacent rows. */
  headerRows: number[]
  /** First data row as printed; '' = the row after the header. */
  dataFirstRow: string
  dataEnd: 'LAST_ROW' | 'FIRST_BLANK_ROW'
  skipBlank: boolean
  stopAtLabel: boolean
  stopColumn: string
  /** Footer labels, one per line. */
  stopLabels: string
  /** Bind columns by letter (exact for this layout) or by header text. */
  bindBy: 'COLUMN' | 'HEADER'
  bindings: Binding[]
  /** CODE field -> printed text -> code. */
  valueMaps: Record<string, Record<string, string>>
  defaults: Record<string, string>
  dates: DateOrder
  numbers: NumberFormat
  /** ISO 4217, '' = the CURRENCY value or the entity's functional currency. */
  currency: string
  weightUnit: 'KG' | 'GRAMS'
  csvEncoding: 'AUTO' | 'UTF_8' | 'WINDOWS_1256'
  csvDelimiter: 'COMMA' | 'SEMICOLON' | 'TAB' | 'PIPE'
  /** XLSX: the sheet that CELL, DATE_RANGE_CELL and LABELED_VALUE sources read ('' = the data sheet). */
  summarySheet: string
  summary: Partial<Record<SummaryKey, SummarySource>>
}

export function initialForm(kind: StatementKind, options: { counterpartyPartyId?: string; name?: string; dataSheet?: string } = {}): MapperForm {
  return {
    kind,
    counterpartyPartyId: options.counterpartyPartyId ?? '',
    name: options.name ?? '',
    baseTemplateId: '',
    dataSheet: options.dataSheet ?? '',
    headerRows: [],
    dataFirstRow: '',
    dataEnd: 'LAST_ROW',
    skipBlank: true,
    stopAtLabel: false,
    stopColumn: 'A',
    stopLabels: '',
    bindBy: 'COLUMN',
    bindings: [],
    valueMaps: {},
    defaults: kind === 'REMITTANCE' ? { LINE_TYPE: 'PARCEL' } : {},
    dates: 'DMY',
    numbers: { ...DEFAULT_NUMBER_FORMAT },
    currency: '',
    weightUnit: 'KG',
    csvEncoding: 'AUTO',
    csvDelimiter: 'COMMA',
    summarySheet: '',
    summary: {},
  }
}

/** Header rows sorted; the first row after them is where data starts unless the form says otherwise. */
export function headerRange(form: Pick<MapperForm, 'headerRows'>): { first: number; count: number; contiguous: boolean } | null {
  if (form.headerRows.length === 0) return null
  const rows = [...form.headerRows].sort((a, b) => a - b)
  return { first: rows[0], count: rows.length, contiguous: rows.every((row, index) => index === 0 || row === rows[index - 1] + 1) }
}

/** The first data row, 0-based. */
export function dataStartRow(form: Pick<MapperForm, 'headerRows' | 'dataFirstRow'>): number {
  const explicit = Number(form.dataFirstRow)
  if (form.dataFirstRow.trim() !== '' && Number.isInteger(explicit) && explicit >= 2) return explicit - 1
  const range = headerRange(form)
  return range ? range.first + range.count : 1
}

export function bindingOf(form: Pick<MapperForm, 'bindings'>, column: number): Binding | undefined {
  return form.bindings.find((binding) => binding.column === column)
}

/** Binds `field` to `column` (each field once, each column once); null unbinds the column. */
export function bindColumn(form: MapperForm, column: number, field: CanonicalField | null): MapperForm {
  const others = form.bindings.filter((binding) => binding.column !== column && binding.field !== field)
  const bindings = field ? [...others, { field, column }].sort((a, b) => a.column - b.column) : others
  return { ...form, bindings }
}

function hasSource(form: MapperForm, key: SummaryKey): boolean {
  const source = form.summary[key]
  if (!source) return false
  switch (source.source) {
    case 'CELL':
    case 'DATE_RANGE_CELL':
      return source.cell.trim() !== ''
    case 'LABELED_VALUE':
      return source.label.trim() !== ''
    case 'CONSTANT':
      return source.value.trim() !== ''
    default:
      return true
  }
}

function sheetFor(form: MapperForm, format: FileFormat): string | undefined {
  if (format !== 'XLSX') return undefined
  return form.summarySheet || form.dataSheet || undefined
}

function toWireSource(form: MapperForm, key: SummaryKey, format: FileFormat): WireValueSource | null {
  if (!hasSource(form, key)) return null
  const source = form.summary[key] as SummarySource
  const sheet = sheetFor(form, format)
  switch (source.source) {
    case 'CELL':
      return { source: 'CELL', ...(sheet ? { sheet } : {}), cell: source.cell.trim().toUpperCase() }
    case 'DATE_RANGE_CELL':
      return { source: 'DATE_RANGE_CELL', ...(sheet ? { sheet } : {}), cell: source.cell.trim().toUpperCase(), part: source.part }
    case 'LABELED_VALUE':
      return { source: 'LABELED_VALUE', ...(sheet ? { sheet } : {}), labelColumn: source.labelColumn, label: source.label.trim(), valueColumn: source.valueColumn }
    case 'DATA_COLUMN':
      return { source: 'DATA_COLUMN', column: source.column, pick: source.pick }
    case 'FILE_NAME':
      return { source: 'FILE_NAME', part: source.fileNamePart }
    case 'CONSTANT':
      return { source: 'CONSTANT', value: source.value.trim() }
    case 'ENTITY_OPENING_DATE':
      return { source: 'ENTITY_OPENING_DATE' }
  }
}

export type BuildContext = { format: FileFormat; model?: GridModel }

/** The DSL document of the form (wire format). */
export function buildDsl(form: MapperForm, context: BuildContext): WireDsl {
  const { format, model } = context
  if (format === 'MT940') return { dslVersion: 1, format: 'MT940', ...(form.currency ? { currency: form.currency } : {}) }
  const range = headerRange(form)
  const headerFirst = range ? range.first + 1 : 1
  const headerCount = range ? range.count : 1
  const columns: WireColumnBinding[] = form.bindings.map(({ field, column }) => {
    const path = form.bindBy === 'HEADER' && model ? headerPath(model, form.headerRows, column) : []
    return path.length > 0 && path.length <= 2 ? { field, header: path } : { field, column: columnLetter(column) }
  })
  const bound = new Set(form.bindings.map((binding) => binding.field))
  const valueMaps: Record<string, Record<string, string>> = {}
  for (const [field, map] of Object.entries(form.valueMaps)) {
    if (!bound.has(field as CanonicalField)) continue
    const entries = Object.entries(map).filter(([printed, code]) => printed.trim() !== '' && code)
    if (entries.length > 0) valueMaps[field] = Object.fromEntries(entries)
  }
  const defaults = Object.fromEntries(Object.entries(form.defaults).filter(([field, value]) => value && FIELD_SPECS[field as CanonicalField]?.kinds.includes(form.kind as R1Kind)))
  const rowFilters: WireRowFilter[] = []
  if (form.skipBlank) rowFilters.push({ filter: 'SKIP_BLANK' })
  const labels = form.stopLabels.split(/\n|,/).map((label) => label.trim()).filter(Boolean)
  if (form.stopAtLabel && labels.length > 0) rowFilters.push({ filter: 'STOP_AT_LABEL', column: form.stopColumn, labels })
  const statement: Record<string, WireValueSource> = {}
  const totals: Record<string, WireValueSource> = {}
  for (const key of summaryKeysFor(form.kind)) {
    const source = toWireSource(form, key, format)
    if (!source) continue
    if (isStatementField(key)) statement[key] = source
    else totals[key] = source
  }
  const numbers = form.numbers.sign === 'DEBIT_CREDIT' || bound.has('DEBIT') ? form.numbers : form.numbers
  return {
    dslVersion: 1,
    format,
    ...(format === 'XLSX' && form.dataSheet ? { sheet: { name: form.dataSheet } } : {}),
    ...(format === 'CSV' ? { csv: { encoding: form.csvEncoding, delimiter: form.csvDelimiter } } : {}),
    header: { firstRow: headerFirst, rowCount: headerCount },
    data: { firstRow: Math.max(dataStartRow(form) + 1, headerFirst + headerCount), end: form.dataEnd },
    columns,
    valueMaps,
    defaults,
    numbers,
    dates: form.dates,
    ...(bound.has('WEIGHT') ? { weightUnit: form.weightUnit } : {}),
    ...(form.currency ? { currency: form.currency.trim().toUpperCase() } : {}),
    rowFilters,
    statement,
    totals,
  }
}

/** The request body of POST /api/import-files/{id}/mapping. */
export function mappingRequest(form: MapperForm, context: BuildContext, draftTemplateId: string | null): TemplateMappingRequest {
  return {
    kind: form.kind,
    counterpartyPartyId: form.counterpartyPartyId || undefined,
    name: form.name.trim(),
    ...(draftTemplateId ? { draftTemplateId } : form.baseTemplateId ? { baseTemplateId: form.baseTemplateId } : {}),
    dsl: toApiDsl(buildDsl(form, context)),
  }
}

/** A stable fingerprint of what a check sent, to tell whether the form changed since (activation needs a fresh preview). */
export function requestSignature(request: TemplateMappingRequest): string {
  const { draftTemplateId: _draft, baseTemplateId: _base, ...rest } = request
  return JSON.stringify(rest)
}

// ---------------------------------------------------------------------------------------------------------------
// Problems (TemplateDslRules and the structural checks of TemplateDsl), shown as the mapper's checklist

export type Problem = { key: string; message: string }

function provides(form: MapperForm, field: CanonicalField): boolean {
  return form.bindings.some((binding) => binding.field === field) || !!form.defaults[field]
}

function fieldName(field: CanonicalField): string {
  return t(`intake.field.${field}` as MessageKey)
}

export function problemsOf(form: MapperForm, context: BuildContext & { needsCounterparty?: boolean }): Problem[] {
  const problems: Problem[] = []
  if (!isR1Kind(form.kind)) return [{ key: 'kind', message: t('intake.mapper.problem.kind') }]
  if (!form.name.trim()) problems.push({ key: 'name', message: t('intake.mapper.problem.name') })
  if (context.needsCounterparty && !form.counterpartyPartyId) problems.push({ key: 'counterparty', message: t('intake.mapper.problem.counterparty') })
  if (context.format === 'MT940') {
    if (form.kind !== 'BANK') problems.push({ key: 'format', message: t('intake.mapper.problem.mt940') })
    return problems
  }
  const range = headerRange(form)
  if (!range) problems.push({ key: 'header', message: t('intake.mapper.problem.headerMissing') })
  else if (range.count > 2) problems.push({ key: 'header', message: t('intake.mapper.problem.headerTooMany') })
  else if (!range.contiguous) problems.push({ key: 'header', message: t('intake.mapper.problem.headerGap') })
  if (form.bindings.length === 0) problems.push({ key: 'columns', message: t('intake.mapper.problem.noColumns') })
  for (const binding of form.bindings) {
    if (!FIELD_SPECS[binding.field].kinds.includes(form.kind)) {
      problems.push({ key: `field.${binding.field}`, message: t('intake.mapper.problem.fieldKind', { field: fieldName(binding.field) }) })
    }
  }
  const requireOne = (...fields: CanonicalField[]) => {
    if (!fields.some((field) => provides(form, field))) {
      problems.push({ key: `require.${fields.join('|')}`, message: t('intake.mapper.problem.requireOne', { fields: fields.map(fieldName).join(t('intake.mapper.problem.or')) }) })
    }
  }
  switch (form.kind) {
    case 'REMITTANCE':
      requireOne('AWB', 'ORDER_NUMBER')
      requireOne('NET_AMOUNT', 'COD_AMOUNT')
      break
    case 'BANK': {
      requireOne('BOOKING_DATE', 'VALUE_DATE')
      const split = provides(form, 'DEBIT') || provides(form, 'CREDIT')
      if (split || form.numbers.sign === 'DEBIT_CREDIT') {
        requireOne('DEBIT')
        requireOne('CREDIT')
        if (form.numbers.sign !== 'DEBIT_CREDIT') problems.push({ key: 'numbers.sign', message: t('intake.mapper.problem.debitCredit') })
        if (provides(form, 'AMOUNT')) problems.push({ key: 'columns.amount', message: t('intake.mapper.problem.amountAndSplit') })
      } else {
        requireOne('AMOUNT')
      }
      break
    }
    case 'COURIER_RESPONSE':
      requireOne('AWB')
      requireOne('ACCEPTED_AMOUNT')
      if (!provides(form, 'DECISION')) requireOne('CLAIMED_AMOUNT')
      break
    case 'OPENING_TB':
      requireOne('ACCOUNT_CODE')
      requireOne('DEBIT')
      requireOne('CREDIT')
      break
    case 'OPENING_ITEMS':
      requireOne('ACCOUNT_CODE')
      requireOne('AMOUNT')
      requireOne('ITEM_TYPE')
      break
  }
  if (form.kind !== 'BANK' && !hasSource(form, 'STATEMENT_REF')) problems.push({ key: 'summary.STATEMENT_REF', message: t('intake.mapper.problem.statementRef') })
  if (form.kind === 'BANK' && !hasSource(form, 'STATEMENT_REF') && !hasSource(form, 'ACCOUNT_REF')) {
    problems.push({ key: 'summary.ACCOUNT_REF', message: t('intake.mapper.problem.accountRef') })
  }
  for (const key of summaryKeysFor(form.kind)) {
    const source = form.summary[key]
    if (!source || !hasSource(form, key)) continue
    if ((source.source === 'CELL' || source.source === 'DATE_RANGE_CELL') && !isCellRef(source.cell.trim().toUpperCase())) {
      problems.push({ key: `summary.${key}`, message: t('intake.mapper.problem.cellRef', { field: summaryLabel(key), value: source.cell }) })
    }
  }
  // The separators must be different characters: ARABIC decimal (U+066B) and ARABIC thousands (U+066C) differ.
  if (form.numbers.decimalSeparator !== 'ARABIC' && form.numbers.decimalSeparator === form.numbers.thousandsSeparator) problems.push({ key: 'numbers', message: t('intake.mapper.problem.separators') })
  if (form.currency && !/^[A-Za-z]{3}$/.test(form.currency.trim())) problems.push({ key: 'currency', message: t('intake.mapper.problem.currency') })
  if (form.stopAtLabel && !form.stopLabels.trim()) problems.push({ key: 'filters', message: t('intake.mapper.problem.stopLabels') })
  return problems
}

/** Advice that does not block a check: without declared totals the oracle falls back to re-reading rows. */
export function warningsOf(form: MapperForm, context: BuildContext): string[] {
  if (context.format === 'MT940' || !isR1Kind(form.kind)) return []
  const warnings: string[] = []
  const totals = summaryKeysFor(form.kind).filter((key) => !isStatementField(key))
  if (!totals.some((key) => hasSource(form, key))) warnings.push(t('intake.mapper.warning.noTotals'))
  return warnings
}

export function summaryLabel(key: SummaryKey): string {
  return t(`intake.summary.${key}` as MessageKey)
}

// ---------------------------------------------------------------------------------------------------------------
// From a DSL back to the form (drafts, and the template a new version starts from)

export type FormFromDsl = { form: MapperForm; unresolved: CanonicalField[] }

function toSummarySource(wire: WireValueSource): SummarySource {
  const source = emptySource(wire.source)
  switch (wire.source) {
    case 'CELL':
      return { ...source, cell: wire.cell }
    case 'DATE_RANGE_CELL':
      return { ...source, cell: wire.cell, part: wire.part }
    case 'LABELED_VALUE':
      return { ...source, label: wire.label, labelColumn: wire.labelColumn, valueColumn: wire.valueColumn }
    case 'DATA_COLUMN':
      return { ...source, column: wire.column ?? 'A', pick: wire.pick }
    case 'FILE_NAME':
      return { ...source, fileNamePart: wire.part }
    case 'CONSTANT':
      return { ...source, value: wire.value }
    default:
      return source
  }
}

/**
 * The form of a saved DSL, resolved against this file's grid: header bindings find their column by header path (the
 * fields it cannot find come back in `unresolved`). Everything else is taken as saved.
 */
export function formFromDsl(base: MapperForm, raw: TemplateDsl | null | undefined, model: GridModel | undefined): FormFromDsl {
  const dsl = fromApiDsl(raw)
  const headerRows = dsl.header?.firstRow ? Array.from({ length: dsl.header.rowCount ?? 1 }, (_, index) => (dsl.header?.firstRow ?? 1) - 1 + index) : base.headerRows
  const unresolved: CanonicalField[] = []
  const bindings: Binding[] = []
  let byHeader = 0
  for (const binding of dsl.columns ?? []) {
    let column = -1
    if (binding.column) column = columnIndex(binding.column)
    else if (binding.header && model) {
      column = findColumnByHeader(model, headerRows, binding.header)
      byHeader += 1
    }
    if (column < 0) unresolved.push(binding.field)
    else bindings.push({ field: binding.field, column })
  }
  const stop = (dsl.rowFilters ?? []).find((filter) => filter.filter === 'STOP_AT_LABEL')
  const summary: Partial<Record<SummaryKey, SummarySource>> = {}
  let summarySheet = base.summarySheet
  for (const [key, wire] of [...Object.entries(dsl.statement ?? {}), ...Object.entries(dsl.totals ?? {})]) {
    summary[key as SummaryKey] = toSummarySource(wire)
    if ('sheet' in wire && wire.sheet) summarySheet = wire.sheet
  }
  const form: MapperForm = {
    ...base,
    dataSheet: dsl.sheet?.name ?? base.dataSheet,
    headerRows,
    dataFirstRow: dsl.data?.firstRow ? String(dsl.data.firstRow) : '',
    dataEnd: dsl.data?.end ?? 'LAST_ROW',
    skipBlank: (dsl.rowFilters ?? []).some((filter) => filter.filter === 'SKIP_BLANK'),
    stopAtLabel: !!stop,
    stopColumn: stop && 'column' in stop ? stop.column : base.stopColumn,
    stopLabels: stop && 'labels' in stop ? stop.labels.join('\n') : base.stopLabels,
    bindBy: byHeader > 0 ? 'HEADER' : 'COLUMN',
    bindings: bindings.sort((a, b) => a.column - b.column),
    valueMaps: { ...(dsl.valueMaps ?? {}) },
    defaults: { ...(dsl.defaults ?? {}) },
    dates: dsl.dates ?? base.dates,
    numbers: { ...DEFAULT_NUMBER_FORMAT, ...dsl.numbers } as NumberFormat,
    currency: dsl.currency ?? '',
    weightUnit: dsl.weightUnit ?? 'KG',
    csvEncoding: dsl.csv?.encoding ?? 'AUTO',
    csvDelimiter: dsl.csv?.delimiter ?? 'COMMA',
    summarySheet,
    summary,
  }
  return { form, unresolved }
}

// ---------------------------------------------------------------------------------------------------------------
// Suggestions

/** Number and date settings guessed from the bound columns' text cells (native number and date cells say nothing). */
export function suggestFormats(form: MapperForm, model: GridModel | undefined): { numbers: NumberFormat; dates: DateOrder | null } | null {
  if (!model) return null
  const start = dataStartRow(form)
  const amounts: string[] = []
  const dates: string[] = []
  for (const binding of form.bindings) {
    const type = FIELD_SPECS[binding.field].type
    if (type !== 'AMOUNT' && type !== 'DATE') continue
    for (const sample of columnSamples(model, binding.column, start, 50)) {
      if (sample.type !== 'TEXT' && sample.type !== null) continue
      if (type === 'AMOUNT') amounts.push(sample.text)
      else dates.push(sample.text)
    }
  }
  const debitCredit = form.bindings.some((binding) => binding.field === 'DEBIT') && form.bindings.some((binding) => binding.field === 'CREDIT')
  return { numbers: detectNumberFormat(amounts, { debitCredit }), dates: detectDateOrder(dates) }
}

/** Value maps of the given templates merged into one lexicon per field (normalized printed text -> code). */
export function knownValueMaps(templates: readonly ImportTemplate[]): Record<string, Map<string, string>> {
  const known: Record<string, Map<string, string>> = {}
  for (const template of templates) {
    for (const [field, map] of Object.entries(fromApiDsl(template.dsl).valueMaps ?? {})) {
      known[field] ??= new Map()
      for (const [printed, code] of Object.entries(map)) {
        const key = normalizeForMatch(printed)
        if (!known[field].has(key)) known[field].set(key, code)
      }
    }
  }
  return known
}

/** The code a printed value maps to without a value map: the enum name itself ("Delivered" -> DELIVERED). */
export function implicitCode(field: CanonicalField, printed: string): string | null {
  const codes = CODE_VALUES[field]
  if (!codes) return null
  const candidate = printed.trim().toUpperCase().replace(/[\s-]+/g, '_')
  return codes.includes(candidate) ? candidate : null
}

/** Fills value-map entries for the column's printed values from the lexicon, keeping what the person chose. */
export function prefillValueMap(form: MapperForm, field: CanonicalField, printedValues: readonly string[], known: Record<string, Map<string, string>>): MapperForm {
  if (!CODE_VALUES[field]) return form
  const current = { ...(form.valueMaps[field] ?? {}) }
  let changed = false
  for (const printed of printedValues) {
    if (current[printed] || implicitCode(field, printed)) continue
    const code = known[field]?.get(normalizeForMatch(printed))
    if (code) {
      current[printed] = code
      changed = true
    }
  }
  return changed ? { ...form, valueMaps: { ...form.valueMaps, [field]: current } } : form
}

/** The party whose code or English name appears in the file name ("nile-statement-2026-11-26.xlsx" -> NILE). */
export function guessCounterparty(fileName: string, parties: readonly Party[]): Party | undefined {
  const words = new Set(fileName.toLowerCase().split(/[^a-z0-9]+/).filter((word) => word.length >= 3))
  return parties.find((party) => {
    const code = party.code?.toLowerCase()
    if (code && words.has(code)) return true
    const first = party.nameEn?.toLowerCase().split(/[^a-z0-9]+/).find((word) => word.length >= 3)
    return !!first && words.has(first)
  })
}

/** "nile-statement-2026-11-26.xlsx" -> "nile-statement-2026-11-26". */
export function fileStem(fileName: string): string {
  const base = fileName.split(/[\\/]/).pop() ?? fileName
  const dot = base.lastIndexOf('.')
  return dot > 0 ? base.slice(0, dot) : base
}
