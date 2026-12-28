import { CircleAlert } from 'lucide-react'
import type { ComponentProps, ReactNode } from 'react'
import { type FieldValues, FormProvider, type UseFormReturn, useFormContext, useFormState } from 'react-hook-form'
import { applyServerErrors } from '@/components/form/server-errors'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { cn } from '@/lib/utils'

type FormProps<TFieldValues extends FieldValues, TOutput> = Omit<ComponentProps<'form'>, 'onSubmit' | 'children'> & {
  form: UseFormReturn<TFieldValues, unknown, TOutput>
  /** Receives the parsed values. Throwing an ApiError maps its field errors onto the form. */
  onSubmit: (values: TOutput) => unknown
  /** Server field names that differ from form paths, e.g. { delivery_date: 'deliveryDate' }. */
  fieldMap?: Readonly<Record<string, string>>
  children: ReactNode
}

/** A form wired to react-hook-form with server error mapping and a form-level error banner. */
export function Form<TFieldValues extends FieldValues, TOutput>({ form, onSubmit, fieldMap, children, className, ...props }: FormProps<TFieldValues, TOutput>) {
  const submit = form.handleSubmit(async (values) => {
    try {
      await onSubmit(values)
    } catch (error) {
      applyServerErrors(form, error, fieldMap)
    }
  })
  return (
    <FormProvider {...form}>
      <form noValidate onSubmit={(event) => void submit(event)} className={cn('flex flex-col gap-5', className)} {...props}>
        <FormRootError />
        {children}
      </form>
    </FormProvider>
  )
}

/** Form-level problem (conflict, server error, unknown fields). Rendered automatically by Form. */
export function FormRootError() {
  const { control } = useFormContext()
  const { errors } = useFormState({ control })
  const message = errors.root?.server?.message
  if (!message) return null
  const [headline, ...details] = message.split('\n')
  return (
    <div role="alert" className="col-span-full flex gap-2.5 rounded-md border border-negative-line bg-negative-subtle px-3 py-2.5 text-[13px] text-negative">
      <CircleAlert className="mt-px size-4 shrink-0" aria-hidden />
      <div className="space-y-0.5">
        <p className="font-medium">{headline}</p>
        {details.map((detail) => (
          <p key={detail} className="text-ink-2">
            {detail}
          </p>
        ))}
      </div>
    </div>
  )
}

type SubmitButtonProps = Omit<ComponentProps<typeof Button>, 'type'> & { pendingLabel?: string }

/** Submit button that disables itself and shows a spinner while the form submits. */
export function SubmitButton({ children, pendingLabel, disabled, ...props }: SubmitButtonProps) {
  const { control } = useFormContext()
  const { isSubmitting } = useFormState({ control })
  return (
    <Button type="submit" disabled={disabled || isSubmitting} {...props}>
      {isSubmitting ? <Spinner /> : null}
      {isSubmitting && pendingLabel ? pendingLabel : children}
    </Button>
  )
}

/** Right-aligned row of form buttons. */
export function FormActions({ className, ...props }: ComponentProps<'div'>) {
  return <div className={cn('flex flex-wrap items-center justify-end gap-2 pt-1', className)} {...props} />
}
