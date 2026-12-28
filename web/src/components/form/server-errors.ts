import { t } from '@/i18n'
import { toApiError } from '@/lib/api'

/** The two react-hook-form methods the mapper needs (method syntax keeps any UseFormReturn assignable). */
export interface ServerErrorTarget {
  getValues(): unknown
  setError(name: string, error: { type: string; message: string }, options?: { shouldFocus?: boolean }): void
}

/** Spring/Bean Validation paths ("lines[0].qty") to react-hook-form paths ("lines.0.qty"). */
export function toFieldPath(field: string): string {
  return field.replace(/\[(\d+)\]/g, '.$1').replace(/^\./, '')
}

/** True when the path names a property that exists in the form values (even if its value is undefined). */
export function hasPath(values: unknown, path: string): boolean {
  if (!path) return false
  let current: unknown = values
  for (const key of path.split('.')) {
    if (current === null || typeof current !== 'object' || !(key in (current as Record<string, unknown>))) return false
    current = (current as Record<string, unknown>)[key]
  }
  return true
}

export const SERVER_ROOT_ERROR = 'root.server' as const

/**
 * Maps a failed submission onto the form: each `errors[{field, message}]` entry of a problem+json response
 * lands on its field (the first one gets focus); anything else (unknown fields, conflicts, 5xx, network)
 * becomes the form-level error shown above the fields.
 *
 * @returns the number of field errors applied
 */
export function applyServerErrors(
  form: ServerErrorTarget,
  error: unknown,
  fieldMap: Readonly<Record<string, string>> = {},
): number {
  const apiError = toApiError(error)
  const values = form.getValues()
  const unmatched: string[] = []
  let applied = 0

  for (const violation of apiError.errors) {
    const path = fieldMap[violation.field] ?? toFieldPath(violation.field)
    if (path && hasPath(values, path)) {
      form.setError(path, { type: 'server', message: violation.message }, { shouldFocus: applied === 0 })
      applied += 1
    } else {
      unmatched.push(violation.field ? `${violation.field}: ${violation.message}` : violation.message)
    }
  }

  if (applied === 0 || unmatched.length > 0) {
    const headline = applied > 0 ? t('kit.form.needsAttention') : apiError.isValidation ? apiError.title : apiError.userMessage
    const message = [headline, ...unmatched].join('\n')
    form.setError(SERVER_ROOT_ERROR, { type: String(apiError.status), message })
  }
  return applied
}
