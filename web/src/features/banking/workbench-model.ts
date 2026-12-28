import type { Connection } from '@/components/kit/ConnectorLines'
import { formatMoney } from '@/i18n'
import type { BankLineDto, MatchAllocationDto, MatchAllocationRequest, MatchCandidateDto, MatchGroupDto } from './api'

/** Test-id qualifier of a business key (SPEC 7): "REMIT:NILE:NE-20261101" -> "remit-nile-ne-20261101". */
export function testIdQualifier(value: string): string {
  return value
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
}

/** Connector keys of the two lists (ConnectorLines finds rows by `data-connector-key`). */
export const lineKey = (bankLineId: string) => `line:${bankLineId}`
export const itemKey = (openItemKey: string) => `item:${openItemKey}`

/**
 * Lines of one match group between its bank lines (left) and its open items (right): one per allocation, from the
 * line at the same position (or the last line), plus one for every further line, so a one-to-three subset-sum match
 * draws three lines and a two-to-one split transfer draws two.
 */
export type NarrationPart = { text: string; marked: boolean }

/** ASCII digits, one character for one character, so offsets stay valid. */
const asciiDigits = (text: string) =>
  text.replace(/[\u0660-\u0669\u06f0-\u06f9]/g, (digit) => String((digit.codePointAt(0) ?? 0) & 0xf))

/** Splits a narration at the quoted spans. A quote is located by its text, because offsets count normalized characters. */
export function markQuotes(narration: string, quotes: readonly { source: string; quote: string }[]): NarrationPart[] {
  const haystack = asciiDigits(narration)
  const spans = quotes
    .filter((quote) => quote.source === 'NARRATION' && quote.quote)
    .map((quote) => ({ from: haystack.indexOf(asciiDigits(quote.quote)), length: quote.quote.length }))
    .filter((span) => span.from >= 0)
    .sort((a, b) => a.from - b.from)
  const parts: NarrationPart[] = []
  let at = 0
  for (const span of spans) {
    const from = Math.max(at, span.from)
    const to = span.from + span.length
    if (to <= at) continue
    if (from > at) parts.push({ text: narration.slice(at, from), marked: false })
    parts.push({ text: narration.slice(from, to), marked: true })
    at = to
  }
  if (at < narration.length) parts.push({ text: narration.slice(at), marked: false })
  return parts
}

export function connectionsOf(group: Pick<MatchGroupDto, 'id' | 'state' | 'bankLines' | 'allocations' | 'currency'>): Connection[] {
  const lines = (group.bankLines ?? []).filter((line) => line.bankLineId)
  const allocations = (group.allocations ?? []).filter((allocation) => allocation.openItemKey)
  if (lines.length === 0 || allocations.length === 0) return []
  const kind = group.state === 'APPROVED' ? 'confirmed' : 'proposed'
  const currency = group.currency ?? 'EGP'
  const connections: Connection[] = allocations.map((allocation, index) => {
    const line = lines[Math.min(index, lines.length - 1)]
    return {
      id: `${group.id}:${allocation.openItemKey}`,
      from: lineKey(line.bankLineId ?? ''),
      to: itemKey(allocation.openItemKey ?? ''),
      kind,
      label: `${line.reference ?? line.lineNo ?? ''} → ${allocation.openItemKey}, ${formatMoney(allocation.amountMinor ?? 0, currency)}`,
    }
  })
  for (const line of lines.slice(allocations.length)) {
    const last = allocations[allocations.length - 1]
    connections.push({
      id: `${group.id}:${line.bankLineId}`,
      from: lineKey(line.bankLineId ?? ''),
      to: itemKey(last.openItemKey ?? ''),
      kind,
      label: `${line.reference ?? line.lineNo ?? ''} → ${last.openItemKey}, ${formatMoney(line.amountMinor ?? 0, currency)}`,
    })
  }
  return connections
}

/**
 * Allocations of a manual proposal: the selected candidates in the order picked, each taking what is still open of the
 * bank amount (signed like the line, docs/spec/banking.md D3) up to its availability. A candidate picked after the
 * amount is used up proposes its full availability, and the server refuses a difference beyond tolerance.
 */
export function planAllocations(lineAmountMinor: number, selected: readonly MatchCandidateDto[]): MatchAllocationRequest[] {
  const sign = lineAmountMinor < 0 ? -1 : 1
  let remaining = Math.abs(lineAmountMinor)
  return selected.map((candidate) => {
    const available = Math.abs(candidate.availableMinor ?? candidate.balanceMinor ?? 0)
    const take = remaining > 0 ? Math.min(available, remaining) : available
    remaining -= take
    return { accountKey: candidate.accountKey ?? '', openItemKey: candidate.openItemKey ?? '', amountMinor: sign * take }
  })
}

export function allocatedOf(allocations: readonly { amountMinor?: number }[]): number {
  return allocations.reduce((sum, allocation) => sum + (allocation.amountMinor ?? 0), 0)
}

/** Reasons a checker's Approve button is off, in the order they are explained (SPEC 3.4, banking.md 8). */
export type ApproveBlock = 'permission' | 'not-proposed' | 'ambiguous' | 'no-request' | 'segregation' | null

export function approveBlock(
  group: Pick<MatchGroupDto, 'state' | 'ambiguous' | 'approvalRequestId' | 'proposedBy'> | undefined,
  userId: string,
  canApprove: boolean,
): ApproveBlock {
  if (!group) return 'not-proposed'
  if (group.proposedBy && group.proposedBy === userId) return 'segregation'
  if (!canApprove) return 'permission'
  if (group.state !== 'PROPOSED') return 'not-proposed'
  if (group.ambiguous) return 'ambiguous'
  if (!group.approvalRequestId) return 'no-request'
  return null
}

/** Whether the caller holds an unexpired review lease on the group. */
export function holdsLease(group: Pick<MatchGroupDto, 'claimedBy' | 'claimExpiresAt'> | undefined, userId: string, now: number): boolean {
  if (!group?.claimedBy || group.claimedBy !== userId) return false
  if (!group.claimExpiresAt) return true
  return Date.parse(group.claimExpiresAt) > now
}

/** Proposals waiting for a checker, oldest bank line first: not ambiguous (a maker resolves those). */
export function reviewQueueOf(lines: readonly BankLineDto[]): BankLineDto[] {
  const seen = new Set<string>()
  const queue: BankLineDto[] = []
  for (const line of lines) {
    const group = line.matchGroup
    if (line.state !== 'PROPOSED' || !group?.id || group.ambiguous || group.state !== 'PROPOSED' || seen.has(group.id)) continue
    seen.add(group.id)
    queue.push(line)
  }
  return queue
}

/** Open items the right-hand list shows: the group's allocations first (so lines can reach them), then candidates. */
export type RightRow =
  | { kind: 'allocation'; key: string; allocation: MatchAllocationDto }
  | { kind: 'candidate'; key: string; candidate: MatchCandidateDto }

export function rightRowsOf(group: MatchGroupDto | undefined, candidates: readonly MatchCandidateDto[]): RightRow[] {
  const rows: RightRow[] = []
  const seen = new Set<string>()
  for (const allocation of group?.allocations ?? []) {
    const key = allocation.openItemKey ?? ''
    if (!key || seen.has(key)) continue
    seen.add(key)
    rows.push({ kind: 'allocation', key, allocation })
  }
  for (const candidate of candidates) {
    const key = candidate.openItemKey ?? ''
    if (!key || seen.has(key)) continue
    seen.add(key)
    rows.push({ kind: 'candidate', key, candidate })
  }
  return rows
}
