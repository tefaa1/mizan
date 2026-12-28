/**
 * Geometry of the ConnectorLines (the matching workbench's lines between a bank line and the remittances it settles).
 * Pure: boxes in, SVG paths out, so the rules are tested without a layout engine.
 */

/** A client rectangle (getBoundingClientRect): only the edges are used. */
export type Box = { top: number; bottom: number; left: number; right: number }

export type ConnectorLink = { id: string; from: string; to: string }

/** Where an end of a line sits relative to its list's visible area. */
export type EndState = 'visible' | 'above' | 'below'

export type ConnectorPath = {
  id: string
  x1: number
  y1: number
  x2: number
  y2: number
  /** Cubic Bézier from the left row's end edge to the right row's start edge. */
  d: string
  fromState: EndState
  toState: EndState
}

export type ConnectorGeometryInput = {
  /** The positioned element the SVG overlay covers; results are relative to its top-left corner. */
  container: Box
  /** Visible areas (scroll viewports) of the two lists. */
  leftViewport: Box
  rightViewport: Box
  /** Row boxes by connector key (rows the list does not render are simply absent). */
  leftRows: ReadonlyMap<string, Box>
  rightRows: ReadonlyMap<string, Box>
  links: readonly ConnectorLink[]
  /** Clamped ends stay this far inside the viewport edge (default 6 px). */
  inset?: number
}

export type ConnectorGeometry = {
  paths: ConnectorPath[]
  /** Links with a row that is not rendered (filtered out, or outside a virtualized window). */
  missing: string[]
}

const round = (value: number) => Math.round(value * 10) / 10

function endY(row: Box, viewport: Box, inset: number): { y: number; state: EndState } {
  const center = (row.top + row.bottom) / 2
  if (center < viewport.top) return { y: Math.min(viewport.top + inset, viewport.bottom), state: 'above' }
  if (center > viewport.bottom) return { y: Math.max(viewport.bottom - inset, viewport.top), state: 'below' }
  return { y: center, state: 'visible' }
}

/** Lines for every link whose rows are both rendered; ends outside a list's viewport are clamped to its edge. */
export function computeConnectorPaths(input: ConnectorGeometryInput): ConnectorGeometry {
  const inset = input.inset ?? 6
  const { container } = input
  const paths: ConnectorPath[] = []
  const missing: string[] = []
  for (const link of input.links) {
    const leftRow = input.leftRows.get(link.from)
    const rightRow = input.rightRows.get(link.to)
    if (!leftRow || !rightRow) {
      missing.push(link.id)
      continue
    }
    const from = endY(leftRow, input.leftViewport, inset)
    const to = endY(rightRow, input.rightViewport, inset)
    // Ends sit on the lists' facing edges: past a classic (space-taking) scrollbar, and the same for a row wider than
    // its list or scrolled sideways.
    const x1 = round(input.leftViewport.right - container.left)
    const x2 = round(input.rightViewport.left - container.left)
    const y1 = round(from.y - container.top)
    const y2 = round(to.y - container.top)
    const bend = round((x2 - x1) / 2)
    paths.push({
      id: link.id,
      x1,
      y1,
      x2,
      y2,
      d: `M ${x1} ${y1} C ${round(x1 + bend)} ${y1}, ${round(x2 - bend)} ${y2}, ${x2} ${y2}`,
      fromState: from.state,
      toState: to.state,
    })
  }
  return { paths, missing }
}
