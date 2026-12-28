import { type AppKind } from '@/features/auth/types'
import { initials } from '@/lib/format'
import { cn } from '@/lib/utils'

type PersonaAvatarProps = {
  name: string
  app?: AppKind
  size?: 'sm' | 'md' | 'lg'
  className?: string
}

const SIZES = {
  sm: 'size-6 text-[10px]',
  md: 'size-8 text-[11px]',
  lg: 'size-10 text-[13px]',
} as const

/** Initials disc: brass on forest for back-office personas, dashed for portal personas. */
export function PersonaAvatar({ name, app = 'backoffice', size = 'md', className }: PersonaAvatarProps) {
  return (
    <span
      aria-hidden
      className={cn(
        'inline-grid shrink-0 place-items-center rounded-full border font-semibold tracking-wide',
        app === 'portal' ? 'border-dashed border-ink-3 bg-surface text-ink-3' : 'border-transparent bg-forest-2 text-brass',
        SIZES[size],
        className,
      )}
    >
      {initials(name)}
    </span>
  )
}
