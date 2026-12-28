import { describe, expect, it } from 'vitest'
import { type Box, computeConnectorPaths } from '@/components/kit/connector-geometry'

const box = (top: number, bottom: number, left: number, right: number): Box => ({ top, bottom, left, right })

// Page coordinates: the overlay starts at (50, 100); both lists show y 100..400.
const container = box(100, 500, 50, 650)
const leftViewport = box(100, 400, 50, 300)
const rightViewport = box(100, 400, 400, 650)

const leftRows = new Map<string, Box>([
  ['visible', box(120, 150, 50, 300)], // centre 135
  ['below', box(420, 450, 50, 300)], // centre 435, scrolled out below
  ['above', box(40, 70, 50, 300)], // centre 55, scrolled out above
  ['wide', box(160, 190, 50, 900)], // wider than its viewport
])
const rightRows = new Map<string, Box>([
  ['r1', box(200, 230, 400, 650)], // centre 215
  ['shifted', box(240, 270, 350, 600)], // scrolled sideways: starts left of its viewport
])

function geometry(links: { id: string; from: string; to: string }[], inset?: number) {
  return computeConnectorPaths({ container, leftViewport, rightViewport, leftRows, rightRows, links, inset })
}

describe('computeConnectorPaths', () => {
  it('draws a cubic curve from the left row end edge to the right row start edge, relative to the overlay', () => {
    const { paths, missing } = geometry([{ id: 'c1', from: 'visible', to: 'r1' }])
    expect(missing).toEqual([])
    expect(paths).toEqual([
      { id: 'c1', x1: 250, y1: 35, x2: 350, y2: 115, d: 'M 250 35 C 300 35, 300 115, 350 115', fromState: 'visible', toState: 'visible' },
    ])
  })

  it('clamps ends whose row scrolled out of view to the viewport edge, and says which edge', () => {
    const { paths } = geometry([
      { id: 'down', from: 'below', to: 'r1' },
      { id: 'up', from: 'above', to: 'r1' },
    ])
    expect(paths[0]).toMatchObject({ y1: 394 - 100, fromState: 'below', toState: 'visible' })
    expect(paths[1]).toMatchObject({ y1: 106 - 100, fromState: 'above' })
  })

  it('keeps ends on the viewport edge when a row is wider than its list or scrolled sideways', () => {
    const { paths } = geometry([{ id: 'w', from: 'wide', to: 'shifted' }])
    expect(paths[0]).toMatchObject({ x1: 250, x2: 350, y1: 75, y2: 155 })
  })

  it('starts on the list edge, past a scrollbar that takes space beside the rows', () => {
    const { paths } = computeConnectorPaths({
      container,
      leftViewport,
      rightViewport,
      leftRows: new Map([['narrow', box(120, 150, 50, 285)]]), // 15 px classic scrollbar on the right of the left list
      rightRows,
      links: [{ id: 's', from: 'narrow', to: 'r1' }],
    })
    expect(paths[0]).toMatchObject({ x1: 250, x2: 350 })
  })

  it('reports links whose rows are not rendered instead of drawing them', () => {
    const { paths, missing } = geometry([
      { id: 'ok', from: 'visible', to: 'r1' },
      { id: 'gone-left', from: 'filtered-out', to: 'r1' },
      { id: 'gone-right', from: 'visible', to: 'virtualized-away' },
    ])
    expect(paths.map((path) => path.id)).toEqual(['ok'])
    expect(missing).toEqual(['gone-left', 'gone-right'])
  })

  it('never puts a clamped end outside a viewport smaller than the inset', () => {
    const tiny = computeConnectorPaths({
      container,
      leftViewport: box(100, 104, 50, 300),
      rightViewport,
      leftRows,
      rightRows,
      links: [{ id: 't', from: 'below', to: 'r1' }],
      inset: 6,
    })
    expect(tiny.paths[0].y1).toBe(0)
  })

  it('rounds to a tenth of a pixel', () => {
    const { paths } = computeConnectorPaths({
      container: box(0.33, 400, 0.33, 600),
      leftViewport: box(0, 400, 0, 250.27),
      rightViewport: box(0, 400, 350.61, 600),
      leftRows: new Map([['a', box(10.1, 30.2, 0, 250.27)]]),
      rightRows: new Map([['b', box(50, 70.05, 350.61, 600)]]),
      links: [{ id: 'r', from: 'a', to: 'b' }],
    })
    expect(paths[0]).toMatchObject({ x1: 249.9, x2: 350.3, y1: 19.8, y2: 59.7 })
  })
})
