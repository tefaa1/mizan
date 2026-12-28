/**
 * Keyboard model of the DataTable (pure, so it is tested without a DOM):
 * ArrowDown / j next row, ArrowUp / k previous row, Home first, End last, PageDown / PageUp one screen.
 * Returns the new row index, or null when the key is not a navigation key (or there are no rows).
 */
export function nextRowIndex(key: string, current: number, count: number, pageSize: number): number | null {
  if (count <= 0) return null
  const last = count - 1
  const from = current < 0 ? -1 : Math.min(current, last)
  const page = Math.max(1, pageSize)
  switch (key) {
    case 'ArrowDown':
    case 'j':
      return from < 0 ? 0 : Math.min(last, from + 1)
    case 'ArrowUp':
    case 'k':
      return from < 0 ? 0 : Math.max(0, from - 1)
    case 'Home':
      return 0
    case 'End':
      return last
    case 'PageDown':
      return from < 0 ? Math.min(last, page - 1) : Math.min(last, from + page)
    case 'PageUp':
      return from < 0 ? 0 : Math.max(0, from - page)
    default:
      return null
  }
}
