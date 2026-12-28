/** Wire types of the ai module (docs/spec/r3.md 3.2, 3.7, 3.11): GET /api/meta/ai, /api/ai/calls, /api/ai/settings. */
export type AiFeatureKey = 'templateDraft' | 'matchSuggest'
export type AiBudgetState = 'OK' | 'WARN' | 'EXHAUSTED'
export type AiBudgetScope = { limitUsdMicros: number; spentUsdMicros: number; state: AiBudgetState }

export type AiStatus = {
  mode: 'off' | 'mock' | 'live' | 'auto'
  model?: string
  effortDefaults?: Record<string, string>
  fixtureSetVersion?: string
  /** From here on: only for a signed-in back-office session. */
  tenantEnabled?: boolean
  features?: Partial<Record<AiFeatureKey, { enabled: boolean; effort: string; batchMax?: number }>>
  budget?: { month: string; state: AiBudgetState; tenant: AiBudgetScope; useCases: Partial<Record<AiFeatureKey, AiBudgetScope>> }
  usage?: { month: string; liveCalls: number; replayCalls: number }
  mockPrefer?: string
}

export type AiUsage = {
  inputTokens: number | null
  outputTokens: number | null
  thinkingTokens: number | null
  cacheReadTokens: number | null
  cacheWriteTokens: number | null
}

export type AiPerson = { id: string; name: string }

export type AiCall = {
  id: string
  correlationId: string
  useCase: string
  turn: number
  mode: 'LIVE' | 'MOCK'
  provenance: 'live' | 'recorded' | 'authored' | 'baseline'
  badge: string | null
  promptVersion: string
  fixtureSetVersion: string | null
  subjectType: string
  subjectId: string | null
  requestedBy: AiPerson
  requestedModel: string
  answeredModel: string | null
  fallback: boolean
  effort: string
  usage: AiUsage
  latencyMs: number
  stopReason: string | null
  refusalCategory: string | null
  outcome: string
  detail: string | null
  proposals: number
  accepted: number
  costUsdMicros: number | null
  billed: boolean
  createdAt: string
}

/** The `ai.trace` message: a run has a new event; its text is read through the scoped GET. */
export type AiTraceNotice = { correlationId: string; seq: number; kind: string }

export type AiTraceEvent = { seq: number; at: string; kind: string; actor: string; payload: Record<string, unknown> }

export type AiUsageRow = { useCase: string; mode: 'LIVE' | 'MOCK'; calls: number; accepted: number; costUsdMicros: number | null }

export type AiCalls = {
  summary: {
    month: string
    rows: AiUsageRow[]
    /** Null while `unpricedCalls` live calls have no known cost. */
    billedUsdMicros: number | null
    unpricedCalls: number
    replayCalls: number
    costPerAcceptedLayoutUsdMicros: number | null
    costPerValidSuggestionUsdMicros: number | null
  } | null
  items: AiCall[]
  nextCursor: string | null
  trace: {
    correlationId: string
    useCase: string | null
    subject: { type: string; id: string | null } | null
    requestedBy: AiPerson | null
    events: AiTraceEvent[]
  } | null
}
