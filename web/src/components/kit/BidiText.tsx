import type { ComponentProps, ElementType, ReactNode } from 'react'
import { cn } from '@/lib/utils'

type BidiTextProps<T extends ElementType> = {
  as?: T
  children?: ReactNode
  className?: string
} & Omit<ComponentProps<T>, 'as' | 'children' | 'className' | 'dir'>

/**
 * Business data that may be Arabic, English or both ("شركة النيل للشحن", a bank narration). `dir="auto"` picks the
 * direction from the first strong character and `unicode-bidi: isolate` keeps the run from reordering the surrounding
 * English UI. Arabic glyphs render in IBM Plex Sans Arabic through the font stack.
 */
export function BidiText<T extends ElementType = 'span'>({ as, children, className, ...props }: BidiTextProps<T>) {
  const Component: ElementType = as ?? 'span'
  return (
    <Component dir="auto" className={cn('bidi-isolate', className)} {...props}>
      {children}
    </Component>
  )
}
