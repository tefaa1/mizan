// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { useState } from 'react'
import { afterEach, describe, expect, it } from 'vitest'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { Drawer } from '@/components/kit/Drawer'

afterEach(cleanup)

/** Opened from code, like a table row's Enter: there is no Radix Trigger to send focus back to. */
function RowWithDrawer() {
  const [open, setOpen] = useState(false)
  return (
    <>
      <button type="button" data-testid="row" onKeyDown={(event) => event.key === 'Enter' && setOpen(true)}>
        BL-000060
      </button>
      <Drawer open={open} onOpenChange={setOpen} title="Bank line" data-testid="drawer">
        <p>Detail</p>
      </Drawer>
    </>
  )
}

function ButtonWithConfirm() {
  const [open, setOpen] = useState(false)
  return (
    <>
      <button type="button" data-testid="reset" onClick={() => setOpen(true)}>
        Reset demo
      </button>
      <ConfirmDialog open={open} onOpenChange={setOpen} title="Reset the demo?" confirmLabel="Reset demo" onConfirm={() => undefined} />
    </>
  )
}

describe('focus return for dialogs opened from code', () => {
  it('puts focus back on the row when the drawer closes', async () => {
    render(<RowWithDrawer />)
    const row = screen.getByTestId('row')
    row.focus()
    fireEvent.keyDown(row, { key: 'Enter' })
    expect(await screen.findByTestId('drawer')).toBeTruthy()
    expect(document.activeElement).not.toBe(row)

    await act(async () => {
      fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' })
    })
    expect(screen.queryByTestId('drawer')).toBeNull()
    // Radix restores focus on a timer after the content unmounts.
    await waitFor(() => expect(document.activeElement).toBe(row))
  })

  it('puts focus back on the button when the confirmation is cancelled', async () => {
    render(<ButtonWithConfirm />)
    const button = screen.getByTestId('reset')
    button.focus()
    fireEvent.click(button)
    const cancel = await screen.findByRole('button', { name: 'Cancel' })
    expect(document.activeElement).toBe(cancel)

    await act(async () => {
      fireEvent.click(cancel)
    })
    expect(screen.queryByRole('alertdialog')).toBeNull()
    await waitFor(() => expect(document.activeElement).toBe(button))
  })
})
