import type { ReactNode } from 'react'
import { useReturnFocus } from '@/components/kit/use-return-focus'
import { Sheet, SheetContent, SheetDescription, SheetFooter, SheetHeader, SheetTitle } from '@/components/ui/sheet'
import { cn } from '@/lib/utils'

export type DrawerProps = {
  open: boolean
  onOpenChange: (open: boolean) => void
  title: ReactNode
  /** Small caps line above the title (record kind: "Bank line", "Remittance"). */
  eyebrow?: ReactNode
  description?: ReactNode
  /** Actions pinned to the bottom (end-aligned). */
  footer?: ReactNode
  /** sm 24rem, md 32rem (default), lg 44rem. */
  size?: 'sm' | 'md' | 'lg'
  children: ReactNode
  className?: string
  'data-testid'?: string
}

const SIZES = { sm: 'sm:max-w-sm', md: 'sm:max-w-lg', lg: 'sm:max-w-2xl' } as const

/**
 * Side panel for the detail of a row without leaving the list (a bank line on the workbench, a journal line).
 * Opens at the end edge (right in English). Focus moves into the panel and returns to the row on close.
 */
export function Drawer({ open, onOpenChange, title, eyebrow, description, footer, size = 'md', children, className, ...props }: DrawerProps) {
  const returnFocus = useReturnFocus(open)
  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        side="right"
        className={cn('w-full gap-0 p-0', SIZES[size], className)}
        data-testid={props['data-testid']}
        onCloseAutoFocus={returnFocus}
      >
        <SheetHeader className="border-b border-line px-5 py-4 pe-12">
          {eyebrow ? <p className="eyebrow">{eyebrow}</p> : null}
          <SheetTitle className="text-base leading-6 font-semibold text-ink">{title}</SheetTitle>
          {description ? <SheetDescription className="text-[13px] text-ink-3">{description}</SheetDescription> : null}
        </SheetHeader>
        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">{children}</div>
        {footer ? <SheetFooter className="flex-row justify-end gap-2 border-t border-line px-5 py-3">{footer}</SheetFooter> : null}
      </SheetContent>
    </Sheet>
  )
}
