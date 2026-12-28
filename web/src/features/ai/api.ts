import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useContext } from 'react'
import { SessionContext } from '@/features/auth/session'
import { t } from '@/i18n'
import { apiPut } from '@/lib/api'
import { apiQuery, cursorQuery } from '@/lib/query'
import type { AiCall, AiCalls, AiStatus } from './types'

export const aiKeys = {
  all: ['ai'] as const,
  status: (sessionKey: string) => ['ai', 'status', sessionKey] as const,
  calls: (month: string) => ['ai', 'calls', month] as const,
  summary: (month: string) => ['ai', 'summary', month] as const,
  trace: (correlationId: string) => ['ai', 'trace', correlationId] as const,
}

/**
 * GET /api/meta/ai for this session (a persona switch is another key). A failed read counts as off: no AI control is
 * better than one that cannot work. With the global mode off it is read once and never again.
 */
export function useAiStatus(): AiStatus | undefined {
  const session = useContext(SessionContext)
  const key = session ? `${session.me.tenant.id}:${session.me.user.id}` : 'public'
  const { data } = useQuery({
    ...apiQuery<AiStatus>(aiKeys.status(key), '/api/meta/ai'),
    staleTime: (query) => (query.state.data?.mode === 'off' ? Infinity : 60_000),
    retry: false,
    meta: { silentError: true },
  })
  return data
}

/** Whether this installation has AI at all; false until the status is known. */
export function useAiInstalled(): boolean {
  const status = useAiStatus()
  return !!status && status.mode !== 'off'
}

export const callsQuery = (month: string) => cursorQuery<AiCall>(aiKeys.calls(month), '/api/ai/calls', { query: { month } })
export const summaryQuery = (month: string) => apiQuery<AiCalls>(aiKeys.summary(month), '/api/ai/calls', { query: { month } })
export const traceQuery = (correlationId: string) => apiQuery<AiCalls>(aiKeys.trace(correlationId), '/api/ai/calls', { query: { correlationId } })


/** PUT /api/ai/settings: the workspace switch. */
export function useSetTenantAi() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (tenantEnabled: boolean) => apiPut<AiStatus>('/api/ai/settings', { tenantEnabled }),
    onSettled: () => queryClient.invalidateQueries({ queryKey: aiKeys.all }),
  })
}

/** USD from micros, to the cent or finer for small amounts. */
export function usd(micros: number): string {
  return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', minimumFractionDigits: 2, maximumFractionDigits: 4 }).format(micros / 1_000_000)
}

/** The honest cost of a call: billed, "not billed (replay)" with what a recording once cost, or unknown. */
export function costLabel(call: Pick<AiCall, 'billed' | 'costUsdMicros'>): string {
  if (!call.billed) return call.costUsdMicros === null ? t('ai.cost.notBilled') : t('ai.cost.replay', { cost: usd(call.costUsdMicros) })
  return call.costUsdMicros === null ? t('ai.cost.unknown') : usd(call.costUsdMicros)
}
