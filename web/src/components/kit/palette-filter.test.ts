import { describe, expect, it } from 'vitest'
import { paletteFilter } from './palette-filter'

describe('paletteFilter', () => {
  it('shows everything for an empty search', () => {
    expect(paletteFilter('Reset demo', '   ')).toBe(1)
  })

  it('does not match scattered letters', () => {
    expect(paletteFilter('Reset demo', 'laila', ['fresh sandbox', 'start over'])).toBe(0)
    expect(paletteFilter('Tarek Mansour', 'reset', ['Finance Manager', 'finance_manager', 'switch persona'])).toBe(0)
  })

  it('ranks the first label word above later words and keywords', () => {
    const first = paletteFilter('Laila Farouk', 'laila', ['Founder and CFO'])
    const later = paletteFilter('Laila Farouk', 'farouk', ['Founder and CFO'])
    const keyword = paletteFilter('Laila Farouk', 'founder', ['Founder and CFO'])
    expect(first).toBe(1)
    expect(later).toBeLessThan(first)
    expect(keyword).toBeLessThan(later)
  })

  it('needs every typed word to match', () => {
    expect(paletteFilter('Audit log', 'audit log', ['go to', 'Platform'])).toBeGreaterThan(0)
    expect(paletteFilter('Audit log', 'audit jobs', ['go to', 'Platform'])).toBe(0)
  })

  it('splits keys and ignores case and diacritics', () => {
    expect(paletteFilter('Amir Saleh', 'ops', ['finance_ops'])).toBeGreaterThan(0)
    expect(paletteFilter('Café order', 'CAFE')).toBe(1)
    expect(paletteFilter('مُنى', 'منى')).toBe(1)
  })

  it('falls back to substrings with a lower score', () => {
    const substring = paletteFilter('Background jobs', 'ground')
    expect(substring).toBeGreaterThan(0)
    expect(substring).toBeLessThan(paletteFilter('Background jobs', 'back'))
  })
})
