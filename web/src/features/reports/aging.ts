import type { AgingBucket } from '@/features/reports/api-types'
import { t } from '@/i18n'
import { humanize } from '@/lib/format'

/** "0–7 BD", "31+ BD"; the API's own label when it sends one. */
export function bucketLabel(bucket: Pick<AgingBucket, 'key' | 'label' | 'fromBd' | 'toBd'>): string {
  if (bucket.label) return bucket.label
  if (typeof bucket.fromBd === 'number' && typeof bucket.toBd === 'number') return t('reports.aging.bucket.range', { from: bucket.fromBd, to: bucket.toBd })
  if (typeof bucket.fromBd === 'number') return t('reports.aging.bucket.open', { from: bucket.fromBd })
  return humanize(bucket.key)
}
