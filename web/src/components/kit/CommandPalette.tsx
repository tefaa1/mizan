import type { LucideIcon } from 'lucide-react'
import { KbdHint } from '@/components/kit/KbdHint'
import { paletteFilter } from '@/components/kit/palette-filter'
import { Command, CommandEmpty, CommandGroup, CommandInput, CommandItem, CommandList, CommandShortcut } from '@/components/ui/command'
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog'
import { t } from '@/i18n'

export type PaletteItem = {
  id: string
  label: string
  /** Group heading (the nav section). */
  group: string
  icon?: LucideIcon
  /** "g c" style go-to shortcut, shown as a hint. */
  shortcut?: string
  /** Extra search words (English). */
  keywords?: readonly string[]
}

export type CommandPaletteProps = {
  open: boolean
  onOpenChange: (open: boolean) => void
  items: readonly PaletteItem[]
  onSelect: (item: PaletteItem) => void
}

/**
 * ⌘K / Ctrl+K: jump to any page the session may open. Navigation only: no actions, no natural-language box (PRODUCT 2).
 * Typed words must start a word of the label or its keywords, so scattered letters never pick the wrong page.
 */
export function CommandPalette({ open, onOpenChange, items, onSelect }: CommandPaletteProps) {
  const groups: Array<{ name: string; items: PaletteItem[] }> = []
  for (const item of items) {
    const group = groups.find((candidate) => candidate.name === item.group)
    if (group) group.items.push(item)
    else groups.push({ name: item.group, items: [item] })
  }
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent showCloseButton={false} className="top-[14%] translate-y-0 gap-0 overflow-hidden p-0 sm:max-w-lg">
        <DialogTitle className="sr-only">{t('kit.palette.title')}</DialogTitle>
        <DialogDescription className="sr-only">{t('kit.palette.description')}</DialogDescription>
        <Command loop filter={paletteFilter} className="rounded-none! bg-transparent" data-testid="command-palette">
          <CommandInput placeholder={t('kit.palette.placeholder')} />
          <CommandList className="max-h-[min(60vh,26rem)] p-1">
            <CommandEmpty>{t('kit.palette.empty')}</CommandEmpty>
            {groups.map((group) => (
              <CommandGroup key={group.name} heading={group.name}>
                {group.items.map((item) => (
                  <CommandItem
                    key={item.id}
                    value={item.label}
                    keywords={[group.name, ...(item.keywords ?? [])]}
                    onSelect={() => {
                      onOpenChange(false)
                      onSelect(item)
                    }}
                    data-testid={`palette-${item.id}`}
                  >
                    {item.icon ? <item.icon aria-hidden /> : null}
                    {item.label}
                    {item.shortcut ? (
                      <CommandShortcut>
                        <KbdHint keys={item.shortcut} />
                      </CommandShortcut>
                    ) : null}
                  </CommandItem>
                ))}
              </CommandGroup>
            ))}
          </CommandList>
        </Command>
      </DialogContent>
    </Dialog>
  )
}
