import { z } from 'zod'

/**
 * Field schemas with messages written for people. Business rules stay on the server (and its
 * problem+json errors map back onto the fields); these only stop obviously bad input early.
 */

export function requiredText(label: string, { max = 200 }: { max?: number } = {}) {
  return z
    .string({ error: `${label} is required` })
    .trim()
    .min(1, { error: `${label} is required` })
    .max(max, { error: `${label} must be ${max} characters or fewer` })
}

export function optionalText({ max = 2000 }: { max?: number } = {}) {
  return z
    .string()
    .trim()
    .max(max, { error: `Must be ${max} characters or fewer` })
    .optional()
}

/** Integer minor units as produced by MoneyField (null when empty). */
export function minorAmount({ label = 'Amount', min = 0 }: { label?: string; min?: number } = {}) {
  return z
    .number({ error: `Enter a valid ${label.toLowerCase()}` })
    .int({ error: `${label} has too many decimals` })
    .min(min, { error: min === 0 ? `${label} cannot be negative` : `${label} is too small` })
}

/** Quantities as produced by NumberField. */
export function quantity({ label = 'Quantity', integer = true, max }: { label?: string; integer?: boolean; max?: number } = {}) {
  let schema = z.number({ error: `Enter a ${label.toLowerCase()}` }).positive({ error: `${label} must be more than zero` })
  if (integer) schema = schema.int({ error: `${label} must be a whole number` })
  if (max !== undefined) schema = schema.max(max, { error: `${label} must be ${max} or less` })
  return schema
}

/** Calendar day as produced by DateField ("YYYY-MM-DD", the JSON shape of a Java LocalDate). */
export function localDate(label = 'Date') {
  return z.string({ error: `${label} is required` }).regex(/^\d{4}-\d{2}-\d{2}$/, { error: `Pick a ${label.toLowerCase()}` })
}
