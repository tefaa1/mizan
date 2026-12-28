import type { LucideIcon } from 'lucide-react'
import { type ReactNode, useState } from 'react'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { useReturnFocus } from '@/components/kit/use-return-focus'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

export type ConfirmDialogProps = {
  open: boolean
  onOpenChange: (open: boolean) => void
  title: string
  description?: ReactNode
  /** Verb that names the outcome ("Reset demo", "Approve match"), never "OK". */
  confirmLabel: string
  cancelLabel?: string
  /** "danger" for destructive or irreversible actions. */
  tone?: 'default' | 'danger'
  icon?: LucideIcon
  /** May return a promise: the dialog stays open with a spinner, closes on success, shows the problem on failure. */
  onConfirm: () => unknown
  confirmTestId?: string
  /** Extra content (a reason field, a summary of what will change). */
  children?: ReactNode
}

/** A confirmation for consequential actions. Focus starts on Cancel; Escape cancels. */
export function ConfirmDialog({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel,
  cancelLabel,
  tone = 'default',
  icon: Icon,
  onConfirm,
  confirmTestId,
  children,
}: ConfirmDialogProps) {
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const returnFocus = useReturnFocus(open)

  const change = (next: boolean) => {
    if (pending) return
    if (!next) setError(null)
    onOpenChange(next)
  }

  const confirm = async () => {
    setPending(true)
    setError(null)
    try {
      await onConfirm()
      setPending(false)
      onOpenChange(false)
    } catch (caught) {
      setPending(false)
      setError(caught)
    }
  }

  return (
    <AlertDialog open={open} onOpenChange={change}>
      <AlertDialogContent className="sm:max-w-md" onCloseAutoFocus={returnFocus}>
        <AlertDialogHeader>
          <AlertDialogTitle className="flex items-center gap-2">
            {Icon ? <Icon aria-hidden className={cn('size-4.5', tone === 'danger' ? 'text-negative' : 'text-ink-2')} /> : null}
            {title}
          </AlertDialogTitle>
          {description ? <AlertDialogDescription className="text-pretty">{description}</AlertDialogDescription> : null}
        </AlertDialogHeader>
        {children}
        {error ? <ProblemAlert error={error} /> : null}
        <AlertDialogFooter>
          <AlertDialogCancel disabled={pending}>{cancelLabel ?? t('common.cancel')}</AlertDialogCancel>
          <Button
            type="button"
            variant={tone === 'danger' ? 'destructive' : 'default'}
            data-testid={confirmTestId}
            disabled={pending}
            aria-busy={pending || undefined}
            onClick={() => void confirm()}
          >
            {pending ? <Spinner className="size-3.5" /> : null}
            {confirmLabel}
          </Button>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}
