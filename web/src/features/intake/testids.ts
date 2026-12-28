/** Test-id qualifier of a code or business key: "STATEMENT_REF" -> "statement-ref", "SWF-2026 10:A" -> "swf-2026-10-a" (SPEC 7). */
export function q(value: string): string {
  return value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')
}
