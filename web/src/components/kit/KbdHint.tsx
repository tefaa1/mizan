import { Fragment } from 'react'
import { Kbd, KbdGroup } from '@/components/ui/kbd'
import { keyLabel } from '@/hooks/use-hotkeys'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

type KbdHintProps = {
  /** Same grammar as useHotkeys: "mod+k" (pressed together) or "g a" (one after the other). */
  keys: string
  className?: string
}

/** Keyboard shortcut hint, rendered for the current platform (⌘ on macOS, Ctrl elsewhere). */
export function KbdHint({ keys, className }: KbdHintProps) {
  const isSequence = keys.trim().includes(' ')
  const parts = isSequence ? keys.trim().split(/\s+/) : keys.split('+')
  const then = t('kit.kbd.then')
  const label = isSequence ? parts.map(keyLabel).join(` ${then} `) : parts.map(keyLabel).join(' + ')
  return (
    <KbdGroup aria-label={label} className={cn('font-mono', className)}>
      {parts.map((part, index) => (
        <Fragment key={`${part}-${index}`}>
          {isSequence && index > 0 ? <span className="font-sans text-[10px] text-ink-3">{then}</span> : null}
          <Kbd className="h-5 min-w-5 border border-line-strong bg-surface px-1 font-mono text-[11px] text-ink-2 shadow-[0_1px_0_var(--line-strong)]">
            {keyLabel(part)}
          </Kbd>
        </Fragment>
      ))}
    </KbdGroup>
  )
}
