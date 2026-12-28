import type { UIMatch } from 'react-router'

/**
 * `handle` of a route. Pages that are in the nav get their breadcrumb from the nav config; deeper pages
 * (an order, a customer) add a crumb here, e.g. `handle: { crumb: (match) => match.params.orderNo }`.
 */
export type RouteHandle = {
  crumb?: string | ((match: UIMatch) => string)
}
