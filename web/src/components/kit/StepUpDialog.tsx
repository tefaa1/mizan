import { useQuery } from '@tanstack/react-query'
import { KeyRound, ShieldCheck } from 'lucide-react'
import { type FormEvent, useEffect, useRef, useState } from 'react'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Spinner } from '@/components/ui/spinner'
import { t } from '@/i18n'
import { apiGet, postStepUp, setStepUpHandler } from '@/lib/api'

/** `GET /api/auth/me` `demoAuthenticator` (demo mode only, r2a 6.3): the persona's current TOTP code. */
export type DemoAuthenticator = { persona?: string; code?: string; secondsRemaining?: number }

export function readDemoAuthenticator(me: unknown): DemoAuthenticator | null {
  const raw = me && typeof me === 'object' ? (me as { demoAuthenticator?: unknown }).demoAuthenticator : undefined
  if (!raw || typeof raw !== 'object') return null
  const value = raw as DemoAuthenticator
  return typeof value.code === 'string' && value.code ? value : null
}

/**
 * The demo authenticator: in demo mode the API shows the persona's current code (fixed public demo secrets), so a
 * visitor can complete a step-up without a phone. Renders nothing in prod mode (no `demoAuthenticator`).
 */
export function DemoAuthenticatorPanel({ onUse }: { onUse?: (code: string) => void }) {
  const query = useQuery({
    queryKey: ['auth', 'me', 'demo-authenticator'],
    queryFn: async ({ signal }) => readDemoAuthenticator(await apiGet<unknown>('/api/auth/me', { signal, notifyOnUnauthorized: false })),
    refetchInterval: 5_000,
    staleTime: 0,
  })
  const value = query.data
  if (!value?.code) return null
  return (
    <div className="flex items-center gap-3 rounded-md border border-dashed border-ink-3 bg-canvas px-3 py-2" data-testid="demo-authenticator">
      <KeyRound aria-hidden className="size-4 shrink-0 text-ink-3" />
      <div className="min-w-0 flex-1 text-xs text-ink-2">
        <span className="block font-medium text-ink">{t('kit.stepUp.demoTitle')}</span>
        <span className="block">{t('kit.stepUp.demoDetail', { seconds: value.secondsRemaining ?? 0 })}</span>
      </div>
      <span className="font-mono text-lg tracking-widest tabular-nums text-ink" data-testid="demo-authenticator-code">
        {value.code}
      </span>
      {onUse ? (
        <Button type="button" variant="outline" size="xs" onClick={() => onUse(value.code as string)} data-testid="demo-authenticator-use">
          {t('kit.stepUp.demoUse')}
        </Button>
      ) : null}
    </div>
  )
}

export type StepUpDialogProps = {
  open: boolean
  onOpenChange: (open: boolean) => void
  /** Called once the code was accepted (the session cookie now carries a fresh step-up). */
  onVerified: () => void
}

/**
 * Asks for the 6-digit authenticator code (P1 `STEP_UP`). Wrong codes show the problem and keep the dialog open. Give it
 * a new `key` per request to start from an empty field.
 */
export function StepUpDialog({ open, onOpenChange, onVerified }: StepUpDialogProps) {
  const [code, setCode] = useState('')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<unknown>(null)

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (pending || !/^\d{6}$/.test(code)) return
    setPending(true)
    setError(null)
    try {
      await postStepUp(code)
      setPending(false)
      onVerified()
    } catch (caught) {
      setPending(false)
      setError(caught)
    }
  }

  return (
    <Dialog open={open} onOpenChange={(next) => !pending && onOpenChange(next)}>
      <DialogContent className="sm:max-w-md" data-testid="stepup-dialog">
        <form onSubmit={(event) => void submit(event)} className="space-y-4">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <ShieldCheck aria-hidden className="size-4.5 text-ink-2" />
              {t('kit.stepUp.title')}
            </DialogTitle>
            <DialogDescription>{t('kit.stepUp.description')}</DialogDescription>
          </DialogHeader>
          <label className="block space-y-1.5 text-[13px] font-medium text-ink">
            <span>{t('kit.stepUp.code')}</span>
            <Input
              autoFocus
              inputMode="numeric"
              autoComplete="one-time-code"
              pattern="\d{6}"
              maxLength={6}
              value={code}
              onChange={(event) => setCode(event.target.value.replace(/\D/g, '').slice(0, 6))}
              className="font-mono tracking-widest"
              data-testid="stepup-code"
            />
          </label>
          <DemoAuthenticatorPanel onUse={setCode} />
          {error ? (
            <div data-testid="stepup-problem">
              <ProblemAlert error={error} />
            </div>
          ) : null}
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => onOpenChange(false)} disabled={pending}>
              {t('common.cancel')}
            </Button>
            <Button type="submit" disabled={pending || code.length !== 6} data-testid="stepup-submit">
              {pending ? <Spinner /> : null}
              {t('kit.stepUp.confirm')}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

/**
 * Mounted once per shell (back office and portal): registers the step-up handler of `@/lib/api`, so any command
 * wrapped in `useStepUp()` opens this dialog on 403 `step_up_required` and retries once after a valid code.
 */
export function StepUpHost() {
  const [open, setOpen] = useState(false)
  const [round, setRound] = useState(0)
  const pending = useRef<((verified: boolean) => void) | null>(null)

  useEffect(() => {
    setStepUpHandler(
      () =>
        new Promise<boolean>((resolve) => {
          pending.current?.(false)
          pending.current = resolve
          setRound((value) => value + 1)
          setOpen(true)
        }),
    )
    return () => {
      setStepUpHandler(undefined)
      pending.current?.(false)
      pending.current = null
    }
  }, [])

  const settle = (verified: boolean) => {
    const resolve = pending.current
    pending.current = null
    setOpen(false)
    resolve?.(verified)
  }

  return <StepUpDialog key={round} open={open} onOpenChange={(next) => (next ? setOpen(true) : settle(false))} onVerified={() => settle(true)} />
}
