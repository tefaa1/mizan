import { type QueryClient, useMutation, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { api } from '@/lib/api'
import { apiQuery } from '@/lib/query'

/** GET /api/go-live (ledger.md 11): state, files, totals, tie-outs computed now, the GO_LIVE approval, opening journal. */
export type GoLive = components['schemas']['GoLiveDto']
export type GoLiveState = NonNullable<GoLive['state']>
export type GoLiveFile = components['schemas']['GoLiveFileDto']
export type TieOutCheck = components['schemas']['TieOutCheckDto']
export type TieOutKind = NonNullable<TieOutCheck['kind']>
export type TieOutRun = components['schemas']['TieOutRunDto']
export type GoLiveSubmission = components['schemas']['GoLiveSubmissionDto']
export type ImportFileDetail = components['schemas']['ImportFileDetail']

/** The state machine in order (ledger.md 8): NOT_STARTED -> IMPORTED -> TIED_OUT -> APPROVED -> POSTED. */
export const GO_LIVE_STATES: readonly GoLiveState[] = ['NOT_STARTED', 'IMPORTED', 'TIED_OUT', 'APPROVED', 'POSTED']

export function isGoLiveState(value: string | null | undefined): value is GoLiveState {
  return !!value && (GO_LIVE_STATES as readonly string[]).includes(value)
}

export const goLiveKeys = {
  all: ['golive'] as const,
  current: ['golive', 'current'] as const,
  importFile: (id: string) => ['golive', 'import-file', id] as const,
}

export const goLiveQuery = apiQuery<GoLive>(goLiveKeys.current, '/api/go-live')

/** The import file behind a go-live file: its intake state and oracle report (intake:read). */
export function importFileQuery(id: string) {
  return apiQuery<ImportFileDetail>(goLiveKeys.importFile(id), `/api/import-files/${encodeURIComponent(id)}`)
}

function refreshGoLive(queryClient: QueryClient) {
  return Promise.all([
    queryClient.invalidateQueries({ queryKey: goLiveKeys.all }),
    queryClient.invalidateQueries({ queryKey: ['approvals'] }),
  ])
}

/** POST /api/go-live/tie-outs (golive:prepare): IMPORTED -> TIED_OUT when every blocking check passes. */
export function useRunTieOuts() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => api.post<TieOutRun>('/api/go-live/tie-outs'),
    onSuccess: (run) => {
      queryClient.setQueryData<GoLive>(goLiveKeys.current, (current) =>
        current ? { ...current, state: run.state ?? current.state, tieOuts: run.report ?? current.tieOuts } : current,
      )
    },
    onSettled: () => refreshGoLive(queryClient),
  })
}

/** POST /api/go-live/submit {note} (golive:prepare): opens the GO_LIVE approval for the finance manager. */
export function useSubmitGoLive() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (note: string) => api.post<GoLiveSubmission>('/api/go-live/submit', note.trim() ? { note: note.trim() } : {}),
    onSuccess: (submission) => {
      queryClient.setQueryData<GoLive>(goLiveKeys.current, (current) =>
        current
          ? {
              ...current,
              state: submission.state ?? current.state,
              approval: { ...current.approval, requestId: submission.approvalRequestId, state: submission.approvalState },
            }
          : current,
      )
    },
    onSettled: () => refreshGoLive(queryClient),
  })
}

/**
 * The R1 tour's selector key (`q()` in e2e/tours/r1-cod-order-to-cash.spec.ts): lower case, every run of other
 * characters one dash, no dash at either end. `CONTROL_ACCOUNT_ITEMS:1200` -> `control-account-items-1200`.
 */
export function testIdKey(value: string): string {
  return value
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
}

/** A stable key for a check: its `checkId`, else kind plus account (older payloads). */
export function checkKey(check: TieOutCheck, index: number): string {
  return check.checkId ?? [check.kind ?? 'check', check.moneyAccountCode ?? check.accountCode ?? String(index)].join(':')
}

export type TieOutGroup = 'control' | 'money' | 'file'

export function tieOutGroup(check: TieOutCheck): TieOutGroup {
  if (check.kind === 'CONTROL_ACCOUNT_ITEMS') return 'control'
  if (check.kind === 'MONEY_ACCOUNT_BALANCE') return 'money'
  return 'file'
}

/** PASSED, FAILED (blocking) or WARNING (a failed check that does not block). */
export function checkResult(check: TieOutCheck): 'PASSED' | 'FAILED' | 'WARNING' {
  if (check.passed) return 'PASSED'
  return check.blocking === false ? 'WARNING' : 'FAILED'
}

/** The current entity (R2b: Books mode shows the full-trial-balance callout). */
export type CurrentEntity = components['schemas']['CurrentEntityDto']
export const currentEntityQuery = apiQuery<CurrentEntity>(['golive', 'current-entity'], '/api/entities/current')
