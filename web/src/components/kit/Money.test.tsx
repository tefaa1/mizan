// @vitest-environment jsdom
import { cleanup, render } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { Money, MoneyCell } from '@/components/kit/Money'
import { srText } from '@/test/dom'

afterEach(cleanup)

/** What sighted users see: the currency code and the signed digits (separate spans, spaced by CSS). */
function visual(container: HTMLElement): string {
  const hidden = container.querySelector('[aria-hidden="true"]')
  return Array.from(hidden?.children ?? [])
    .map((part) => part.textContent ?? '')
    .join(' ')
}

/** Intl may use narrow or regular no-break spaces; compare with plain spaces. */
const plain = (text: string) => text.replace(/[\u00a0\u202f]/g, ' ')

describe('Money', () => {
  it('shows minor units with the currency decimals, grouping and the code', () => {
    const { container } = render(<Money minor={125_050} currency="EGP" />)
    expect(visual(container)).toBe('EGP 1,250.50')
    expect(plain(srText(container))).toBe('1,250.50 Egyptian pounds')
  })

  it('writes negatives with a real minus sign and says "minus"', () => {
    const { container } = render(<Money minor={-125_050} currency="EGP" />)
    expect(visual(container)).toBe('EGP \u22121,250.50')
    expect(visual(container)).not.toContain('-')
    expect(plain(srText(container))).toBe('minus 1,250.50 Egyptian pounds')
    expect(container.querySelector('[data-negative="true"]')).not.toBeNull()
    expect(container.querySelector('[data-minor="-125050"][data-currency="EGP"]')).not.toBeNull()
  })

  it('uses three decimals for KWD and accepts bigint and string minor units', () => {
    const { container, rerender } = render(<Money minor={1_234_567n} currency="KWD" showCurrency={false} />)
    expect(visual(container)).toBe('1,234.567')
    rerender(<Money minor="-5" currency="KWD" showCurrency={false} />)
    expect(visual(container)).toBe('\u22120.005')
  })

  it('renders zero without a sign', () => {
    const { container } = render(<Money minor={0} currency="EGP" sign="always" />)
    expect(visual(container)).toBe('EGP 0.00')
  })

  it('can force a plus sign on positive amounts', () => {
    const { container } = render(<Money minor={1_000} currency="EGP" sign="always" showCurrency={false} />)
    expect(visual(container)).toBe('+10.00')
  })

  it('colours only positive amounts with emphasis="auto", never negative ones', () => {
    const positive = render(<Money minor={100} currency="EGP" emphasis="auto" />)
    expect(positive.container.innerHTML).toContain('text-money')
    cleanup()
    const negative = render(<Money minor={-100} currency="EGP" emphasis="auto" />)
    expect(negative.container.innerHTML).not.toContain('text-money')
  })

  it('MoneyCell is end-aligned for numeric columns', () => {
    const { container } = render(<MoneyCell minor={42} currency="EGP" />)
    expect((container.firstElementChild as HTMLElement).className).toContain('text-end')
  })
})
