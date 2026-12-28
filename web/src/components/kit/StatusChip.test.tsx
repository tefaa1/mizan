// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react'
import { Flag } from 'lucide-react'
import { afterEach, describe, expect, it } from 'vitest'
import { defineStatuses, STATUS_TONES, statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'

afterEach(cleanup)

const STATEMENT_STATUS = defineStatuses({
  FOOTED: { tone: 'positive', label: 'kitPage.status.matched' },
  DOES_NOT_FOOT: { tone: 'negative', label: 'kitPage.status.rejected' },
})

describe('StatusChip', () => {
  it('always shows an icon and words, never colour alone', () => {
    for (const tone of STATUS_TONES) {
      const { container } = render(<StatusChip tone={tone} label={`Tone ${tone}`} />)
      const chip = container.querySelector(`[data-tone="${tone}"]`)
      expect(chip, tone).not.toBeNull()
      expect(chip?.querySelector('svg[aria-hidden="true"]'), tone).not.toBeNull()
      expect(chip?.textContent).toBe(`Tone ${tone}`)
      cleanup()
    }
  })

  it('gives each tone its own icon shape', () => {
    const shapes = new Set<string>()
    for (const tone of STATUS_TONES) {
      const { container } = render(<StatusChip tone={tone} label={tone} />)
      shapes.add(container.querySelector('svg')?.getAttribute('class') ?? '')
      cleanup()
    }
    expect(shapes.size).toBe(STATUS_TONES.length)
  })

  it('accepts a custom icon', () => {
    const { container } = render(<StatusChip tone="info" label="Flagged" icon={Flag} />)
    expect(container.querySelector('svg')?.getAttribute('class')).toContain('lucide-flag')
  })

  it('maps a feature vocabulary to tone and translated label', () => {
    render(<StatusChip {...statusChipProps(STATEMENT_STATUS, 'DOES_NOT_FOOT')} />)
    const chip = screen.getByText('Rejected').closest('[data-tone]')
    expect(chip?.getAttribute('data-tone')).toBe('negative')
    expect(chip?.getAttribute('data-state')).toBe('DOES_NOT_FOOT')
  })

  it('shows unknown codes as neutral words instead of failing', () => {
    expect(statusChipProps(STATEMENT_STATUS, 'PARTIALLY_MATCHED')).toEqual({ tone: 'neutral', label: 'Partially matched', state: 'PARTIALLY_MATCHED' })
    expect(statusChipProps(STATEMENT_STATUS, null)).toEqual({ tone: 'neutral', label: 'Unknown' })
  })
})
