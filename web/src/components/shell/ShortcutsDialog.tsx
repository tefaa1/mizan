import type { NavEntry } from '@/app/feature'
import { KbdHint } from '@/components/kit/KbdHint'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { type MessageKey, t } from '@/i18n'

type ShortcutsDialogProps = { open: boolean; onOpenChange: (open: boolean) => void; entries: readonly NavEntry[] }

const ANYWHERE: ReadonlyArray<{ keys: string; label: MessageKey }> = [
  { keys: 'mod+k', label: 'shell.shortcuts.palette' },
  { keys: 'mod+b', label: 'shell.shortcuts.sidebar' },
  { keys: '?', label: 'shell.shortcuts.list' },
  { keys: 'escape', label: 'shell.shortcuts.escape' },
]

const TABLES: ReadonlyArray<{ keys: string; label: MessageKey }> = [
  { keys: 'j', label: 'shell.shortcuts.nextRow' },
  { keys: 'k', label: 'shell.shortcuts.previousRow' },
  { keys: 'home', label: 'shell.shortcuts.firstLast' },
  { keys: 'enter', label: 'shell.shortcuts.openRow' },
]

/** Keyboard reference; the "go to" list comes from the nav entries this persona may see. */
export function ShortcutsDialog({ open, onOpenChange, entries }: ShortcutsDialogProps) {
  const goTo = entries.filter((entry) => entry.shortcut).map((entry) => ({ keys: entry.shortcut as string, label: t(entry.label) }))
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="sm:max-w-xl" data-testid="shortcuts-dialog">
        <DialogHeader>
          <DialogTitle>{t('shell.shortcuts.title')}</DialogTitle>
          <DialogDescription>{t('shell.shortcuts.description')}</DialogDescription>
        </DialogHeader>
        <div className="grid gap-6 sm:grid-cols-2">
          <div className="space-y-5">
            <ShortcutList title={t('shell.shortcuts.anywhere')} items={ANYWHERE.map((item) => ({ keys: item.keys, label: t(item.label) }))} />
            <ShortcutList title={t('shell.shortcuts.tables')} items={TABLES.map((item) => ({ keys: item.keys, label: t(item.label) }))} />
          </div>
          {goTo.length > 0 ? <ShortcutList title={t('shell.shortcuts.goTo')} items={goTo} /> : null}
        </div>
      </DialogContent>
    </Dialog>
  )
}

function ShortcutList({ title, items }: { title: string; items: ReadonlyArray<{ keys: string; label: string }> }) {
  return (
    <section>
      <h3 className="eyebrow mb-1.5">{title}</h3>
      <dl className="divide-y divide-line text-[13px]">
        {items.map((item) => (
          <div key={item.keys} className="flex items-center justify-between gap-3 py-1.5">
            <dt className="text-ink-2">{item.label}</dt>
            <dd>
              <KbdHint keys={item.keys} />
            </dd>
          </div>
        ))}
      </dl>
    </section>
  )
}
