import type { ReactNode } from 'react'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { cn } from '@/lib/utils'

export type PageHeaderProps = {
  title: string
  /** Small caps line above the title: the section, or the record kind ("Journal"). */
  eyebrow?: ReactNode
  description?: ReactNode
  /** Primary and secondary actions, end-aligned. One primary (green) action at most. */
  actions?: ReactNode
  /** Facts under the title: status chip, business date, counts. */
  meta?: ReactNode
  /** Sets the browser tab title to "<title> · Mizan" (default true). */
  documentTitle?: boolean
  className?: string
}

/** The top of every back-office page: one h1, an optional eyebrow, facts and actions. */
export function PageHeader({ title, eyebrow, description, actions, meta, documentTitle = true, className }: PageHeaderProps) {
  useDocumentTitle(documentTitle ? title : undefined)
  return (
    <header className={cn('mb-5 flex flex-wrap items-start justify-between gap-x-6 gap-y-3', className)}>
      <div className="min-w-0 space-y-1">
        {eyebrow ? <p className="eyebrow">{eyebrow}</p> : null}
        <h1 className="text-xl leading-7 font-semibold tracking-tight text-balance text-ink">{title}</h1>
        {description ? <div className="max-w-3xl text-[13px] text-pretty text-ink-3">{description}</div> : null}
        {meta ? <div className="flex flex-wrap items-center gap-x-3 gap-y-1.5 pt-1 text-[13px] text-ink-2">{meta}</div> : null}
      </div>
      {actions ? <div className="flex shrink-0 flex-wrap items-center gap-2">{actions}</div> : null}
    </header>
  )
}
