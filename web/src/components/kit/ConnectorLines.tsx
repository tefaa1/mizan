import { type CSSProperties, type ReactNode, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { type Box, type ConnectorLink, type ConnectorPath, computeConnectorPaths } from '@/components/kit/connector-geometry'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

export type Connection = ConnectorLink & {
  /** "confirmed" (solid, money green), "proposed" (dashed ink: a suggestion waiting for a checker). */
  kind?: 'confirmed' | 'proposed'
  /** Accessible description ("Bank line 0042 to remittance SWIFT-118, EGP 12,000.00"). */
  label: string
}

export type ConnectorLinesProps = {
  connections: readonly Connection[]
  /** The two lists. Each row that can be connected carries `data-connector-key="<key>"`. */
  left: ReactNode
  right: ReactNode
  leftLabel: string
  rightLabel: string
  /** The highlighted connection (controlled), e.g. while its row is focused. */
  activeId?: string | null
  onActiveChange?: (id: string | null) => void
  /** Enter or click on a connection in the list. */
  onSelect?: (connection: Connection) => void
  /** Height of each list's scroll area. */
  height?: number | string
  /** Width of the gutter the lines cross (px). */
  gutter?: number
  className?: string
  'data-testid'?: string
}

function boxOf(element: Element): Box {
  const rect = element.getBoundingClientRect()
  return { top: rect.top, bottom: rect.bottom, left: rect.left, right: rect.right }
}

/** Attribute-selector-safe key (CSS.escape is not available everywhere the kit is tested). */
function keySelector(key: string): string {
  return `[data-connector-key="${key.replace(/["\\]/g, (char) => `\\${char}`)}"]`
}

function rowBoxes(list: HTMLElement | null, keys: readonly string[]): Map<string, Box> {
  const boxes = new Map<string, Box>()
  if (!list) return boxes
  for (const key of new Set(keys)) {
    const row = list.querySelector(keySelector(key))
    if (row) boxes.set(key, boxOf(row))
  }
  return boxes
}

/**
 * Two lists side by side with SVG lines between the rows that belong together (a bank credit and the remittances it
 * settles). Lines are recomputed on scroll and resize; an end whose row scrolled away is clamped to the list's edge and
 * drawn faded. The SVG is decorative: the same connections are a list of buttons below, so keyboard and screen-reader
 * users can review them, and focusing one highlights its line and scrolls both rows into view.
 */
export function ConnectorLines({
  connections,
  left,
  right,
  leftLabel,
  rightLabel,
  activeId: activeIdProp,
  onActiveChange,
  onSelect,
  height = 360,
  gutter = 72,
  className,
  ...props
}: ConnectorLinesProps) {
  const containerRef = useRef<HTMLDivElement>(null)
  const leftRef = useRef<HTMLDivElement>(null)
  const rightRef = useRef<HTMLDivElement>(null)
  const frame = useRef(0)
  const [paths, setPaths] = useState<ConnectorPath[]>([])
  const [size, setSize] = useState({ width: 0, height: 0 })
  const [localActive, setLocalActive] = useState<string | null>(null)
  const activeId = activeIdProp !== undefined ? activeIdProp : localActive

  const setActive = (id: string | null) => {
    setLocalActive(id)
    onActiveChange?.(id)
  }

  const measure = useCallback(() => {
    const container = containerRef.current
    const leftList = leftRef.current
    const rightList = rightRef.current
    if (!container || !leftList || !rightList) return
    const geometry = computeConnectorPaths({
      container: boxOf(container),
      leftViewport: boxOf(leftList),
      rightViewport: boxOf(rightList),
      leftRows: rowBoxes(leftList, connections.map((connection) => connection.from)),
      rightRows: rowBoxes(rightList, connections.map((connection) => connection.to)),
      links: connections,
    })
    setPaths(geometry.paths)
    setSize({ width: container.clientWidth, height: container.clientHeight })
  }, [connections])

  const schedule = useCallback(() => {
    cancelAnimationFrame(frame.current)
    frame.current = requestAnimationFrame(measure)
  }, [measure])

  useLayoutEffect(() => {
    measure()
  }, [measure])

  useEffect(() => {
    const leftList = leftRef.current
    const rightList = rightRef.current
    leftList?.addEventListener('scroll', schedule, { passive: true })
    rightList?.addEventListener('scroll', schedule, { passive: true })
    window.addEventListener('resize', schedule)
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(schedule)
    if (observer && containerRef.current) observer.observe(containerRef.current)
    // Rows added, removed or re-sorted inside a list move the ends without any scroll or resize.
    const mutations = typeof MutationObserver === 'undefined' ? null : new MutationObserver(schedule)
    for (const list of [leftList, rightList]) if (list && mutations) mutations.observe(list, { childList: true, subtree: true })
    return () => {
      cancelAnimationFrame(frame.current)
      leftList?.removeEventListener('scroll', schedule)
      rightList?.removeEventListener('scroll', schedule)
      window.removeEventListener('resize', schedule)
      observer?.disconnect()
      mutations?.disconnect()
    }
  }, [schedule])

  const reveal = (connection: Connection) => {
    for (const [list, key] of [
      [leftRef.current, connection.from],
      [rightRef.current, connection.to],
    ] as const) {
      list?.querySelector(keySelector(key))?.scrollIntoView?.({ block: 'nearest' })
    }
  }

  const byId = new Map(connections.map((connection) => [connection.id, connection]))
  const activeKeys = activeId ? byId.get(activeId) : undefined

  return (
    <div className={cn('space-y-3', className)} data-testid={props['data-testid']}>
      <div
        ref={containerRef}
        className="relative grid min-w-0"
        style={{ gridTemplateColumns: `minmax(0,1fr) ${gutter}px minmax(0,1fr)` } as CSSProperties}
        data-active-from={activeKeys?.from}
        data-active-to={activeKeys?.to}
      >
        <section aria-label={leftLabel} className="panel min-w-0 overflow-hidden">
          <div ref={leftRef} className="scroll-thin overflow-auto overscroll-contain" style={{ maxHeight: height }}>
            {left}
          </div>
        </section>
        <div aria-hidden />
        <section aria-label={rightLabel} className="panel min-w-0 overflow-hidden">
          <div ref={rightRef} className="scroll-thin overflow-auto overscroll-contain" style={{ maxHeight: height }}>
            {right}
          </div>
        </section>
        <svg
          aria-hidden
          className="pointer-events-none absolute inset-0 overflow-visible"
          width={size.width || undefined}
          height={size.height || undefined}
          data-testid="connector-svg"
        >
          {paths.map((path) => {
            const connection = byId.get(path.id)
            const proposed = connection?.kind === 'proposed'
            const isActive = activeId === path.id
            const offscreen = path.fromState !== 'visible' || path.toState !== 'visible'
            return (
              <g key={path.id} data-connection={path.id} data-active={isActive || undefined} data-offscreen={offscreen || undefined}>
                <path
                  d={path.d}
                  fill="none"
                  stroke={proposed ? 'var(--ink-2)' : 'var(--money)'}
                  strokeWidth={isActive ? 2.5 : 1.5}
                  strokeDasharray={proposed ? '5 4' : undefined}
                  strokeLinecap="round"
                  opacity={activeId && !isActive ? 0.25 : offscreen ? 0.45 : 1}
                />
                <circle cx={path.x1} cy={path.y1} r={isActive ? 3.5 : 2.5} fill={proposed ? 'var(--ink-2)' : 'var(--money)'} />
                <circle cx={path.x2} cy={path.y2} r={isActive ? 3.5 : 2.5} fill={proposed ? 'var(--ink-2)' : 'var(--money)'} />
              </g>
            )
          })}
        </svg>
      </div>
      <section aria-label={t('kit.connector.listLabel')}>
        <p className="eyebrow mb-1">{t('kit.connector.count', { count: connections.length })}</p>
        {connections.length === 0 ? (
          <p className="text-[13px] text-ink-3">{t('kit.connector.none')}</p>
        ) : (
          <ul className="flex flex-wrap gap-1.5" onMouseLeave={() => setActive(null)}>
            {connections.map((connection) => {
              const isActive = activeId === connection.id
              return (
                <li key={connection.id}>
                  <button
                    type="button"
                    aria-pressed={isActive}
                    data-connection={connection.id}
                    onFocus={() => {
                      setActive(connection.id)
                      reveal(connection)
                    }}
                    onBlur={() => setActive(null)}
                    onMouseEnter={() => setActive(connection.id)}
                    onClick={() => onSelect?.(connection)}
                    className={cn(
                      'inline-flex items-center gap-1.5 rounded-md border px-2 py-1 text-start text-xs outline-none',
                      'focus-visible:ring-2 focus-visible:ring-ring/40',
                      isActive ? 'border-money bg-money-subtle text-ink' : 'border-line bg-surface text-ink-2 hover:bg-hover',
                    )}
                  >
                    <span
                      aria-hidden
                      className={cn('h-0 w-4 border-t-2', connection.kind === 'proposed' ? 'border-dashed border-ink-2' : 'border-money')}
                    />
                    {connection.label}
                    {connection.kind === 'proposed' ? <span className="text-ink-3">({t('kit.connector.proposed')})</span> : null}
                  </button>
                </li>
              )
            })}
          </ul>
        )}
      </section>
    </div>
  )
}
