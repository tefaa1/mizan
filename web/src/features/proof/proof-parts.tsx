import { FileJson } from 'lucide-react'
import type { ReactNode } from 'react'
import type { ArtifactStamp } from '@/features/proof/proof-model'
import { tp } from '@/features/proof/tp'
import { formatDateTime } from '@/i18n'

export function Missing({ note }: { note?: string | null }) {
  return (
    <span className="inline-flex flex-wrap items-baseline gap-1 text-caution" data-missing="true">
      <span className="font-medium">{tp('proof.missing')}</span>
      {note ? <span className="text-xs text-ink-3">({note})</span> : null}
    </span>
  )
}

/** The artifact a tile was read from, and that artifact's own stamp when it carries one. */
export function Artifact({ file, stamp }: { file: string | null | undefined; stamp?: ArtifactStamp | null }) {
  if (!file) return null
  const facts = [stamp?.commit, stamp?.date ? formatDateTime(stamp.date) : null, stamp?.cpuModel ?? stamp?.os].filter(Boolean)
  return (
    <p className="mt-auto flex flex-wrap items-center gap-1 pt-2 text-[11px] text-ink-3" data-artifact={file}>
      <FileJson aria-hidden className="size-3.5 shrink-0" />
      <span>{tp('proof.artifact', { file })}</span>
      {facts.length > 0 ? <span data-stamp="true">({facts.join(', ')})</span> : null}
    </p>
  )
}

export function Section({ id, title, summary, children }: { id: string; title: string; summary: string; children: ReactNode }) {
  return (
    <section aria-labelledby={id} className="space-y-3">
      <div className="space-y-0.5">
        <h2 id={id} className="text-base font-semibold text-ink">
          {title}
        </h2>
        <p className="max-w-3xl text-[13px] text-pretty text-ink-3">{summary}</p>
      </div>
      {children}
    </section>
  )
}
