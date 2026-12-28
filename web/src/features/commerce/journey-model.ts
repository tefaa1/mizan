import type { JourneyStep, MoneyJourney } from '@/features/commerce/api'

/**
 * Journals and open items can belong to several shipments of one order (a remittance journal clears many AWBs). Test
 * ids must be unique on the page, so only the first shipment that shows a journal or an item carries its test id.
 * Returns journal id -> shipment id and item key -> shipment id of those first occurrences.
 */
export function firstOccurrences(journeys: readonly (MoneyJourney | undefined)[]): { journals: Map<string, string>; items: Map<string, string> } {
  const journals = new Map<string, string>()
  const items = new Map<string, string>()
  for (const journey of journeys) {
    if (!journey) continue
    const shipmentId = journey.shipment.id
    for (const journal of journey.journals) if (!journals.has(journal.id)) journals.set(journal.id, shipmentId)
    for (const item of journey.openItems) if (!items.has(item.itemKey)) items.set(item.itemKey, shipmentId)
  }
  return { journals, items }
}

/** Where a step of the journey comes from: the screen of its source record, or null when there is none to open. */
export function stepLink(step: JourneyStep, journey: MoneyJourney): string | null {
  switch (step.stage) {
    case 'ORDERED':
      return `/app/orders/${journey.order.id}`
    case 'POSTED': {
      const journalId = journey.businessEvent?.journalId ?? journey.journals.find((journal) => journal.sourceModule === 'commerce')?.id
      return journalId ? `/app/journals/${journalId}` : null
    }
    case 'REMITTED': {
      const settlement = journey.settlements.find((candidate) => candidate.status !== 'SUPERSEDED') ?? journey.settlements[0]
      return settlement ? `/app/statements/${settlement.statementId}` : null
    }
    case 'BANKED': {
      const journal = journey.journals.find((candidate) => candidate.sourceModule === 'banking')
      return journal ? `/app/journals/${journal.id}` : '/app/workbench'
    }
    case 'EXCEPTION':
    case 'EXPIRED':
    case 'WRITTEN_OFF':
      return '/app/exceptions'
    case 'CLAIMED':
    case 'RECOVERED': {
      const claimId = journey.exceptions.find((exception) => exception.claimId)?.claimId
      return claimId ? `/app/claims/${claimId}` : '/app/exceptions'
    }
    default:
      return null
  }
}
