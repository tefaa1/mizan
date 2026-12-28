import { useQuery } from '@tanstack/react-query'
import { useMemo } from 'react'
import { type Party, partiesQuery } from '@/features/intake/api'

export type PartyDirectory = { byId: Map<string, Party>; providers: Party[]; banks: Party[]; ready: boolean }

/** Providers and banks by party id (names in lists, pickers in the upload zone and the mapper). */
export function useParties(): PartyDirectory {
  const providers = useQuery(partiesQuery('PROVIDER'))
  const banks = useQuery(partiesQuery('BANK'))
  const ready = !providers.isPending && !banks.isPending
  return useMemo(() => {
    const byId = new Map<string, Party>()
    for (const party of [...(providers.data ?? []), ...(banks.data ?? [])]) if (party.id) byId.set(party.id, party)
    return { byId, providers: providers.data ?? [], banks: banks.data ?? [], ready }
  }, [providers.data, banks.data, ready])
}

/** English name, else code, else Arabic name. */
export function partyName(party: Party | undefined): string {
  return party?.nameEn || party?.code || party?.nameAr || '—'
}
