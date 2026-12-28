import type { ComponentProps } from 'react'
import { CopyButton } from '@/components/kit/CopyButton'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

type CodeIdProps = {
  /** AWB, journal number, account code, statement reference, open-item key. */
  value: string
  /** Adds a copy button (detail pages; not in dense tables). */
  copyable?: boolean
} & Omit<ComponentProps<'span'>, 'children'>

/** A code or id in Geist Mono with slashed zeros, so O/0 and l/1 never get confused. */
export function CodeId({ value, copyable, className, ...props }: CodeIdProps) {
  return (
    <span className={cn('inline-flex items-center gap-0.5', className)} {...props}>
      <span className="code-id text-ink" translate="no">
        {value}
      </span>
      {copyable ? <CopyButton value={value} label={t('kit.copy.value', { value })} /> : null}
    </span>
  )
}
