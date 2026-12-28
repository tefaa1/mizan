import { z } from 'zod'
import { Form, FormActions, SubmitButton } from '@/components/form/Form'
import { TextareaField } from '@/components/form/fields'
import { useZodForm } from '@/components/form/use-zod-form'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { t } from '@/i18n'

type ReasonDialogProps = {
  open: boolean
  onOpenChange: (open: boolean) => void
  title: string
  description?: string
  label: string
  hint?: string
  submitLabel: string
  /** Characters allowed (the API's limit: 2,000 for decisions, 500 for revocations). */
  maxLength: number
  /** Receives the trimmed reason; throwing a ProblemError shows it in the dialog (the form maps it). */
  onSubmit: (reason: string) => Promise<unknown>
  testId: string
}

/**
 * A decision that needs a written reason (reject an approval, revoke a grant): one required text field, the API's
 * problem shown in place, the dialog closes when the call succeeds.
 */
export function ReasonDialog({ open, onOpenChange, title, description, label, hint, submitLabel, maxLength, onSubmit, testId }: ReasonDialogProps) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="sm:max-w-md" data-testid={testId}>
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          {description ? <DialogDescription className="text-pretty">{description}</DialogDescription> : null}
        </DialogHeader>
        {open ? (
          <ReasonForm
            label={label}
            hint={hint}
            submitLabel={submitLabel}
            maxLength={maxLength}
            testId={testId}
            onCancel={() => onOpenChange(false)}
            onSubmit={async (reason) => {
              await onSubmit(reason)
              onOpenChange(false)
            }}
          />
        ) : null}
      </DialogContent>
    </Dialog>
  )
}

type ReasonFormProps = {
  label: string
  hint?: string
  submitLabel: string
  maxLength: number
  testId: string
  onCancel: () => void
  onSubmit: (reason: string) => Promise<void>
}

function ReasonForm({ label, hint, submitLabel, maxLength, testId, onCancel, onSubmit }: ReasonFormProps) {
  const schema = z.object({
    reason: z
      .string({ error: t('approvals.reject.reasonRequired') })
      .trim()
      .min(1, { error: t('approvals.reject.reasonRequired') })
      .max(maxLength, { error: t('approvals.reject.reasonTooLong', { max: maxLength }) }),
  })
  const form = useZodForm(schema, { defaultValues: { reason: '' } })
  return (
    <Form form={form} onSubmit={(values) => onSubmit(values.reason)} data-testid={`${testId}-form`}>
      <TextareaField<{ reason: string }> name="reason" label={label} description={hint} required rows={4} />
      <FormActions>
        <Button type="button" variant="ghost" onClick={onCancel}>
          {t('common.cancel')}
        </Button>
        <SubmitButton variant="destructive" data-testid={`${testId}-submit`}>
          {submitLabel}
        </SubmitButton>
      </FormActions>
    </Form>
  )
}
