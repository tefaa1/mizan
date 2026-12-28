// @vitest-environment jsdom
import { cleanup, render, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { Waterfall, type WaterfallStep } from '@/components/kit/Waterfall'
import { stubReducedMotion } from '@/test/dom'

let restore: (() => void) | undefined
afterEach(() => {
  cleanup()
  restore?.()
  restore = undefined
})

const STEPS: WaterfallStep[] = [
  { kind: 'band', key: 'fees', label: 'Courier fees', amountMinor: 5_894_000 },
  { kind: 'subtotal', key: 'remitted', label: 'Remitted' },
  { kind: 'band', key: 'banked', label: 'Banked', amountMinor: 120_213_000, tone: 'money' },
  { kind: 'band', key: 'unexplained', label: 'Unexplained', amountMinor: 2_328_000, tone: 'negative' },
]

const plain = (text: string | null) => (text ?? '').replace(/[\u00a0\u202f]/g, ' ')

function renderWaterfall(steps = STEPS, total = 128_435_000) {
  return render(<Waterfall title="Swift Courier, November" currency="EGP" total={{ label: 'Collected', amountMinor: total }} steps={steps} data-testid="waterfall" />)
}

describe('Waterfall', () => {
  it('draws one bar per step and a figure table for screen readers', () => {
    restore = stubReducedMotion(false)
    renderWaterfall()
    const figure = screen.getByTestId('waterfall')
    expect(figure.getAttribute('data-balanced')).toBe('true')
    expect(figure.querySelectorAll('[data-bar]')).toHaveLength(5)
    expect(screen.queryByRole('alert')).toBeNull()
    const table = within(figure).getByRole('table')
    const rows = within(table).getAllByRole('row').slice(1)
    expect(rows.map((row) => plain(row.textContent))).toEqual([
      'CollectedEGP 1,284,350.00',
      'Courier feesEGP 58,940.00',
      'RemittedEGP 1,225,410.00',
      'BankedEGP 1,202,130.00',
      'UnexplainedEGP 23,280.00',
    ])
  })

  it('says so, with the exact difference, when the bands do not add up', () => {
    restore = stubReducedMotion(false)
    renderWaterfall(STEPS.slice(0, 3))
    expect(screen.getByTestId('waterfall').getAttribute('data-balanced')).toBe('false')
    const alert = screen.getByRole('alert')
    expect(plain(alert.textContent)).toContain('difference EGP +23,280.00')
  })

  it('animates the bars only when the system allows motion', () => {
    restore = stubReducedMotion(false)
    const { unmount } = renderWaterfall()
    expect(screen.getByTestId('waterfall').querySelector('[data-animated]')?.getAttribute('data-animated')).toBe('true')
    expect(document.querySelectorAll('.mizan-bar-grow').length).toBe(5)
    unmount()
    restore()
    restore = stubReducedMotion(true)
    renderWaterfall()
    expect(screen.getByTestId('waterfall').querySelector('[data-animated]')?.getAttribute('data-animated')).toBe('false')
    expect(document.querySelectorAll('.mizan-bar-grow').length).toBe(0)
  })

  it('hatches the unexplained band so it does not rely on colour', () => {
    restore = stubReducedMotion(true)
    renderWaterfall()
    expect(document.querySelector('[data-bar="unexplained"] [data-hatched]')).not.toBeNull()
    expect(document.querySelector('[data-bar="banked"] [data-hatched]')).toBeNull()
  })
})
