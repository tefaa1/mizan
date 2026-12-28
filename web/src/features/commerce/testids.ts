/** Test-id qualifier of a code or business key: "SHIPMENT:SW40320058" -> "shipment-sw40320058" (SPEC 7). */
export function q(value: string): string {
  return value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')
}
