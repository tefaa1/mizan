import { CalendarDays } from 'lucide-react'
import { type ComponentProps, type ReactNode, useId, useState } from 'react'
import { type FieldError as RhfFieldError, type FieldPath, type FieldValues, useController, useFormContext } from 'react-hook-form'
import { Button } from '@/components/ui/button'
import { Calendar } from '@/components/ui/calendar'
import { Field, FieldDescription, FieldError, FieldLabel } from '@/components/ui/field'
import { Input } from '@/components/ui/input'
import { InputGroup, InputGroupAddon, InputGroupInput, InputGroupText } from '@/components/ui/input-group'
import { Popover, PopoverContent, PopoverTrigger } from '@/components/ui/popover'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select'
import { Textarea } from '@/components/ui/textarea'
import { t } from '@/i18n'
import { formatLocalDate, parseNumber } from '@/lib/format'
import { minorToInputString, parseMoneyToMinor } from '@/lib/money'
import { cn } from '@/lib/utils'

/**
 * Form fields on react-hook-form + shadcn Field. Each field reads the form from context (render them
 * inside <Form>), wires label, description and error ids for screen readers, and shows zod or server
 * messages under the control.
 */

type BaseFieldProps<T extends FieldValues> = {
  name: FieldPath<T>
  label: ReactNode
  description?: ReactNode
  required?: boolean
  disabled?: boolean
  className?: string
}

function useFieldIds(error: RhfFieldError | undefined, description: ReactNode) {
  const id = useId()
  const descriptionId = description ? `${id}-description` : undefined
  const errorId = error ? `${id}-error` : undefined
  const describedBy = [descriptionId, errorId].filter(Boolean).join(' ') || undefined
  return { id, descriptionId, errorId, describedBy }
}

function FieldFrame({
  id,
  label,
  description,
  descriptionId,
  error,
  errorId,
  required,
  className,
  children,
}: {
  id: string
  label: ReactNode
  description?: ReactNode
  descriptionId?: string
  error?: RhfFieldError
  errorId?: string
  required?: boolean
  className?: string
  children: ReactNode
}) {
  return (
    <Field data-invalid={error ? true : undefined} className={cn('gap-1.5', className)}>
      <FieldLabel htmlFor={id} className="text-[13px] font-medium">
        {label}
        {required ? (
          <span aria-hidden className="text-negative">
            *
          </span>
        ) : null}
      </FieldLabel>
      {children}
      {description ? (
        <FieldDescription id={descriptionId} className="text-[12px]">
          {description}
        </FieldDescription>
      ) : null}
      <FieldError id={errorId} errors={error ? [error] : undefined} className="text-[12px]" />
    </Field>
  )
}

// ---------------------------------------------------------------------------------------------------------

type TextFieldProps<T extends FieldValues> = BaseFieldProps<T> & {
  type?: 'text' | 'email' | 'tel' | 'url' | 'search' | 'password'
  placeholder?: string
  autoComplete?: string
  /** "auto" (default) lets Arabic names render right-to-left; use "ltr" for codes and emails. */
  dir?: 'auto' | 'ltr' | 'rtl'
}

export function TextField<T extends FieldValues>({ name, label, description, required, disabled, className, type = 'text', placeholder, autoComplete, dir = 'auto' }: TextFieldProps<T>) {
  const { control } = useFormContext<T>()
  const { field, fieldState } = useController({ name, control, disabled })
  const ids = useFieldIds(fieldState.error, description)
  return (
    <FieldFrame {...ids} label={label} description={description} error={fieldState.error} required={required} className={className}>
      <Input
        id={ids.id}
        type={type}
        dir={dir}
        placeholder={placeholder}
        autoComplete={autoComplete}
        aria-invalid={fieldState.invalid || undefined}
        aria-describedby={ids.describedBy}
        aria-required={required || undefined}
        {...field}
        value={(field.value as string | undefined) ?? ''}
      />
    </FieldFrame>
  )
}

type TextareaFieldProps<T extends FieldValues> = BaseFieldProps<T> & { placeholder?: string; rows?: number }

export function TextareaField<T extends FieldValues>({ name, label, description, required, disabled, className, placeholder, rows = 3 }: TextareaFieldProps<T>) {
  const { control } = useFormContext<T>()
  const { field, fieldState } = useController({ name, control, disabled })
  const ids = useFieldIds(fieldState.error, description)
  return (
    <FieldFrame {...ids} label={label} description={description} error={fieldState.error} required={required} className={className}>
      <Textarea
        id={ids.id}
        dir="auto"
        rows={rows}
        placeholder={placeholder}
        aria-invalid={fieldState.invalid || undefined}
        aria-describedby={ids.describedBy}
        aria-required={required || undefined}
        {...field}
        value={(field.value as string | undefined) ?? ''}
      />
    </FieldFrame>
  )
}

/**
 * Keeps the text a person is typing separate from the parsed value in the form, and re-syncs when the
 * form value changes from outside (reset, setValue).
 */
function useParsedInput<TValue>(value: TValue, format: (value: TValue) => string) {
  const [entry, setEntry] = useState(() => ({ text: format(value), value }))
  let current = entry
  if (!Object.is(value, entry.value)) {
    // Adjusting state during render (React's "store information from previous renders" pattern).
    current = { text: format(value), value }
    setEntry(current)
  }
  return {
    text: current.text,
    /** The person typed `text`, which parses to `parsed` (kept as typed, not reformatted). */
    typed: (text: string, parsed: TValue) => setEntry({ text, value: parsed }),
    /** Shows the canonical format of the current value, e.g. on blur. */
    normalize: () => setEntry((previous) => ({ text: format(previous.value), value: previous.value })),
  }
}

type NumberFieldProps<T extends FieldValues> = BaseFieldProps<T> & {
  placeholder?: string
  /** Unit shown after the input, e.g. "ctn" or "hours". */
  unit?: string
}

const formatNumberInput = (value: unknown) => (typeof value === 'number' && Number.isFinite(value) ? String(value) : '')

/** Number input that accepts "1,250" and Arabic-Indic digits; stores a number, null when empty, NaN when invalid. */
export function NumberField<T extends FieldValues>({ name, label, description, required, disabled, className, placeholder, unit }: NumberFieldProps<T>) {
  const { control } = useFormContext<T>()
  const { field, fieldState } = useController({ name, control, disabled })
  const ids = useFieldIds(fieldState.error, description)
  const { text, typed } = useParsedInput<unknown>(field.value, formatNumberInput)

  return (
    <FieldFrame {...ids} label={label} description={description} error={fieldState.error} required={required} className={className}>
      <InputGroup className="bg-transparent">
        <InputGroupInput
          id={ids.id}
          ref={field.ref}
          name={field.name}
          inputMode="decimal"
          dir="ltr"
          autoComplete="off"
          placeholder={placeholder}
          disabled={field.disabled}
          className="text-end tabular-nums"
          aria-invalid={fieldState.invalid || undefined}
          aria-describedby={ids.describedBy}
          aria-required={required || undefined}
          value={text}
          onChange={(event) => {
            const raw = event.target.value
            const parsed = raw.trim() === '' ? null : (parseNumber(raw) ?? Number.NaN)
            typed(raw, parsed)
            field.onChange(parsed)
          }}
          onBlur={field.onBlur}
        />
        {unit ? (
          <InputGroupAddon align="inline-end">
            <InputGroupText className="text-[12px]">{unit}</InputGroupText>
          </InputGroupAddon>
        ) : null}
      </InputGroup>
    </FieldFrame>
  )
}

type MoneyFieldProps<T extends FieldValues> = BaseFieldProps<T> & { currency: string; placeholder?: string }

/**
 * Money input: people type major units ("1,250.50", "١٢٥٠٫٥"), the form holds integer minor units
 * (125050) exactly as the API expects. Too many decimals for the currency make the value NaN (invalid).
 */
export function MoneyField<T extends FieldValues>({ name, label, description, required, disabled, className, currency, placeholder }: MoneyFieldProps<T>) {
  const { control } = useFormContext<T>()
  const { field, fieldState } = useController({ name, control, disabled })
  const ids = useFieldIds(fieldState.error, description)
  const format = (value: unknown) => (typeof value === 'number' && Number.isFinite(value) ? minorToInputString(value, currency) : '')
  const { text, typed, normalize } = useParsedInput<unknown>(field.value, format)

  return (
    <FieldFrame {...ids} label={label} description={description} error={fieldState.error} required={required} className={className}>
      <InputGroup className="bg-transparent">
        <InputGroupAddon>
          <InputGroupText className="font-mono text-[11px] tracking-wide">{currency.toUpperCase()}</InputGroupText>
        </InputGroupAddon>
        <InputGroupInput
          id={ids.id}
          ref={field.ref}
          name={field.name}
          inputMode="decimal"
          dir="ltr"
          autoComplete="off"
          placeholder={placeholder ?? '0.00'}
          disabled={field.disabled}
          className="text-end tabular-nums"
          aria-invalid={fieldState.invalid || undefined}
          aria-describedby={ids.describedBy}
          aria-required={required || undefined}
          value={text}
          onChange={(event) => {
            const raw = event.target.value
            const parsed = raw.trim() === '' ? null : (parseMoneyToMinor(raw, currency) ?? Number.NaN)
            typed(raw, parsed)
            field.onChange(parsed)
          }}
          onBlur={() => {
            if (typeof field.value === 'number' && Number.isFinite(field.value)) normalize()
            field.onBlur()
          }}
        />
      </InputGroup>
    </FieldFrame>
  )
}

export type SelectOption = { value: string; label: ReactNode; disabled?: boolean }

type SelectFieldProps<T extends FieldValues> = BaseFieldProps<T> & { options: readonly SelectOption[]; placeholder?: string }

export function SelectField<T extends FieldValues>({ name, label, description, required, disabled, className, options, placeholder = 'Choose…' }: SelectFieldProps<T>) {
  const { control } = useFormContext<T>()
  const { field, fieldState } = useController({ name, control, disabled })
  const ids = useFieldIds(fieldState.error, description)
  return (
    <FieldFrame {...ids} label={label} description={description} error={fieldState.error} required={required} className={className}>
      <Select
        name={field.name}
        value={(field.value as string | undefined) ?? ''}
        onValueChange={(value) => field.onChange(value)}
        disabled={field.disabled}
        onOpenChange={(open) => {
          if (!open) field.onBlur()
        }}
      >
        <SelectTrigger
          id={ids.id}
          ref={field.ref}
          className="w-full"
          aria-invalid={fieldState.invalid || undefined}
          aria-describedby={ids.describedBy}
          aria-required={required || undefined}
        >
          <SelectValue placeholder={placeholder} />
        </SelectTrigger>
        <SelectContent>
          {options.map((option) => (
            <SelectItem key={option.value} value={option.value} disabled={option.disabled}>
              {option.label}
            </SelectItem>
          ))}
        </SelectContent>
      </Select>
    </FieldFrame>
  )
}

function parseLocalDate(value: unknown): Date | undefined {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return undefined
  const [year, month, day] = value.split('-').map(Number)
  return new Date(year, month - 1, day)
}

function toLocalDateValue(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

type DateFieldProps<T extends FieldValues> = BaseFieldProps<T> & {
  placeholder?: string
  /** Disable days, e.g. `{ before: new Date() }`. */
  disabledDays?: ComponentProps<typeof Calendar>['disabled']
}

/** Calendar day picker; the form value is a "YYYY-MM-DD" string (Java LocalDate), null when empty. */
export function DateField<T extends FieldValues>({ name, label, description, required, disabled, className, placeholder = t('kit.form.pickDate'), disabledDays }: DateFieldProps<T>) {
  const { control } = useFormContext<T>()
  const { field, fieldState } = useController({ name, control, disabled })
  const ids = useFieldIds(fieldState.error, description)
  const [open, setOpen] = useState(false)
  const selected = parseLocalDate(field.value)

  return (
    <FieldFrame {...ids} label={label} description={description} error={fieldState.error} required={required} className={className}>
      <Popover
        open={open}
        onOpenChange={(next) => {
          setOpen(next)
          if (!next) field.onBlur()
        }}
      >
        <PopoverTrigger asChild>
          <Button
            id={ids.id}
            ref={field.ref}
            type="button"
            variant="outline"
            disabled={field.disabled}
            aria-invalid={fieldState.invalid || undefined}
            aria-describedby={ids.describedBy}
            aria-required={required || undefined}
            className={cn('w-full justify-between border-input bg-transparent font-normal tabular-nums', !selected && 'text-ink-3')}
          >
            {selected ? formatLocalDate(field.value as string) : placeholder}
            <CalendarDays className="text-ink-3" aria-hidden />
          </Button>
        </PopoverTrigger>
        <PopoverContent className="w-auto p-0" align="start">
          <Calendar
            mode="single"
            selected={selected}
            defaultMonth={selected}
            disabled={disabledDays}
            onSelect={(date: Date | undefined) => {
              field.onChange(date ? toLocalDateValue(date) : null)
              setOpen(false)
            }}
            autoFocus
          />
        </PopoverContent>
      </Popover>
    </FieldFrame>
  )
}
