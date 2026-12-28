// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { StepUpHost } from '@/components/kit/StepUpDialog'
import { ProblemError, withStepUp } from '@/lib/api'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

describe('StepUpHost', () => {
  it('shows the demo code, posts STEP_UP and retries the refused command', async () => {
    const posted: unknown[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (url === '/api/auth/me') return json(200, { demoAuthenticator: { persona: 'owner', code: '123456', secondsRemaining: 17 } })
        if (url === '/api/auth/credentials') {
          posted.push(JSON.parse(String(init?.body)))
          return json(200, { purpose: 'STEP_UP', stepUpUntil: '2026-12-02T10:05:00Z' })
        }
        return json(200, {})
      }),
    )
    document.cookie = 'XSRF-TOKEN=t'
    render(
      <QueryClientProvider client={new QueryClient()}>
        <StepUpHost />
      </QueryClientProvider>,
    )
    const command = vi
      .fn<() => Promise<string>>()
      .mockRejectedValueOnce(new ProblemError({ status: 403, title: 'Step-up required', code: 'step_up_required' }))
      .mockResolvedValueOnce('released')

    let result: Promise<string> | undefined
    act(() => {
      result = withStepUp(command)
    })
    expect(await screen.findByTestId('stepup-dialog')).toBeTruthy()
    expect((await screen.findByTestId('demo-authenticator-code')).textContent).toBe('123456')
    fireEvent.click(screen.getByTestId('demo-authenticator-use'))
    expect((screen.getByTestId('stepup-code') as HTMLInputElement).value).toBe('123456')
    fireEvent.click(screen.getByTestId('stepup-submit'))

    await expect(result).resolves.toBe('released')
    expect(posted).toEqual([{ purpose: 'STEP_UP', totpCode: '123456' }])
    expect(command).toHaveBeenCalledTimes(2)
    await waitFor(() => expect(screen.queryByTestId('stepup-dialog')).toBeNull())
  })
})
