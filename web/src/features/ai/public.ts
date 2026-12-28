/**
 * The ai feature's public surface: the one cross-feature import R3 allows (docs/spec/r3.md 3.12, D22).
 *
 * - `AiControl` around every AI button, trace link, banner and per-call badge of a tenant screen (`data-ai-control`).
 * - `AiAdmin` and `AiModeBadge` for installation-level UI (`data-ai-admin`).
 * - Records ("Drafted by AI" on a template) carry neither: they stay visible in every mode.
 */
export { AiAdmin, AiBadge, AiControl, AiGate, AiModeBadge } from './AiGate'
export { AiTraceDrawer, type AiTraceDrawerProps } from './AiTraceDrawer'
export { aiKeys, costLabel, traceQuery, useAiInstalled, useAiStatus } from './api'
export type { AiCall, AiFeatureKey, AiStatus } from './types'
