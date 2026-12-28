import { z } from 'zod'
import { Form, FormActions, SubmitButton } from '@/components/form/Form'
import { TextField } from '@/components/form/fields'
import { useZodForm } from '@/components/form/use-zod-form'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { isTotpCode, verifyStepUp } from '@/features/auth/stepUp'
import { t } from '@/i18n'

type StepUpDialogProps = {
  open: boolean
  onOpenChange: (open: boolean) => void
  /** Called after the server accepted the code (the cookie now carries the step-up). */
  onVerified: () => void
}

/** The step-up prompt (r2a 6.1): one 6-digit TOTP code; a wrong code shows the API's problem in place. */
export function StepUpDialog({ open, onOpenChange, onVerified }: StepUpDialogProps) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="sm:max-w-sm" data-testid="stepup-dialog">
        <DialogHeader>
          <DialogTitle>{t('auth.stepUp.title')}</DialogTitle>
          <DialogDescription className="text-pretty">{t('auth.stepUp.description')}</DialogDescription>
        </DialogHeader>
        {open ? <StepUpForm onCancel={() => onOpenChange(false)} onVerified={onVerified} /> : null}
        <p className="text-xs text-ink-3">{t('auth.stepUp.demoHint')}</p>
      </DialogContent>
    </Dialog>
  )
}

function StepUpForm({ onCancel, onVerified }: { onCancel: () => void; onVerified: () => void }) {
  const schema = z.object({
    code: z.string().refine(isTotpCode, { error: t('auth.stepUp.codeInvalid') }),
  })
  const form = useZodForm(schema, { defaultValues: { code: '' } })
  return (
    <Form
      form={form}
      onSubmit={async (values) => {
        await verifyStepUp(values.code.replace(/\s/g, ''))
        onVerified()
      }}
      data-testid="stepup-form"
    >
      <TextField<{ code: string }> name="code" label={t('auth.stepUp.code')} required autoComplete="one-time-code" dir="ltr" />
      <FormActions>
        <Button type="button" variant="ghost" onClick={onCancel}>
          {t('common.cancel')}
        </Button>
        <SubmitButton data-testid="stepup-submit">{t('auth.stepUp.submit')}</SubmitButton>
      </FormActions>
    </Form>
  )
}
