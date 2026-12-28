// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { type Connection, ConnectorLines } from '@/components/kit/ConnectorLines'

type Rect = { top: number; bottom: number; left: number; right: number }

/** jsdom has no layout: place the overlay, the two list viewports and the rows by hand. */
const ROWS: Record<string, Rect> = {
  'bank-1': { top: 10, bottom: 40, left: 0, right: 250 },
  'bank-2': { top: 340, bottom: 370, left: 0, right: 250 }, // scrolled below the 300 px viewport
  'remit-1': { top: 60, bottom: 90, left: 330, right: 580 },
  'remit-2': { top: 100, bottom: 130, left: 330, right: 580 },
}

function rectOf(element: Element): Rect {
  const key = element.getAttribute('data-connector-key')
  if (key && ROWS[key]) return ROWS[key]
  const section = element.parentElement?.getAttribute('aria-label')
  if (section === 'Bank lines') return { top: 0, bottom: 300, left: 0, right: 250 }
  if (section === 'Remittances') return { top: 0, bottom: 300, left: 330, right: 580 }
  if (element.querySelector(':scope > svg')) return { top: 0, bottom: 300, left: 0, right: 580 }
  return { top: 0, bottom: 0, left: 0, right: 0 }
}

let saved: typeof Element.prototype.getBoundingClientRect
beforeAll(() => {
  saved = Element.prototype.getBoundingClientRect
  Element.prototype.getBoundingClientRect = function getBoundingClientRect(this: Element) {
    const rect = rectOf(this)
    return { ...rect, x: rect.left, y: rect.top, width: rect.right - rect.left, height: rect.bottom - rect.top, toJSON: () => rect } as DOMRect
  }
})
afterAll(() => {
  Element.prototype.getBoundingClientRect = saved
})
afterEach(cleanup)

const CONNECTIONS: Connection[] = [
  { id: 'c1', from: 'bank-1', to: 'remit-1', kind: 'confirmed', label: 'BL-1 to R-1' },
  { id: 'c2', from: 'bank-2', to: 'remit-2', kind: 'proposed', label: 'BL-2 to R-2' },
  { id: 'c3', from: 'bank-9', to: 'remit-1', kind: 'confirmed', label: 'BL-9 to R-1' },
]

function List({ keys }: { keys: string[] }) {
  return (
    <ul>
      {keys.map((key) => (
        <li key={key} data-connector-key={key}>
          {key}
        </li>
      ))}
    </ul>
  )
}

function renderLines(onSelect = vi.fn()) {
  render(
    <ConnectorLines
      connections={CONNECTIONS}
      leftLabel="Bank lines"
      rightLabel="Remittances"
      left={<List keys={['bank-1', 'bank-2']} />}
      right={<List keys={['remit-1', 'remit-2']} />}
      onSelect={onSelect}
      gutter={80}
    />,
  )
  return onSelect
}

const group = (id: string) => document.querySelector(`g[data-connection="${id}"]`)

describe('ConnectorLines', () => {
  it('draws a line per connection whose rows are rendered, from row edge to row edge', () => {
    renderLines()
    expect(group('c1')?.querySelector('path')?.getAttribute('d')).toBe('M 250 25 C 290 25, 290 75, 330 75')
    expect(group('c2')).not.toBeNull()
    expect(group('c3')).toBeNull()
    expect(screen.getByTestId('connector-svg').getAttribute('aria-hidden')).toBe('true')
  })

  it('fades lines whose row is scrolled out of view and dashes proposals', () => {
    renderLines()
    expect(group('c2')?.getAttribute('data-offscreen')).toBe('true')
    expect(group('c2')?.querySelector('path')?.getAttribute('stroke-dasharray')).toBe('5 4')
    expect(group('c1')?.getAttribute('data-offscreen')).toBeNull()
    expect(group('c1')?.querySelector('path')?.getAttribute('stroke-dasharray')).toBeNull()
  })

  it('lists every connection as a button for keyboard and screen-reader users', () => {
    const onSelect = renderLines()
    expect(screen.getByText('3 connections')).toBeTruthy()
    const button = screen.getByRole('button', { name: /BL-2 to R-2/ })
    expect(button.textContent).toContain('(proposed)')
    fireEvent.focus(button)
    expect(button.getAttribute('aria-pressed')).toBe('true')
    expect(group('c2')?.getAttribute('data-active')).toBe('true')
    fireEvent.click(button)
    expect(onSelect).toHaveBeenCalledWith(CONNECTIONS[1])
    fireEvent.blur(button)
    expect(group('c2')?.getAttribute('data-active')).toBeNull()
  })
})
