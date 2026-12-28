import { PlaceholderScreen } from '@/components/kit/PlaceholderScreen'
import { t } from '@/i18n'

/** The demo guide (platform lane: GET /api/demo/files lists the tour's sample files). Placeholder until it lands. */
export function DemoGuidePage() {
  return <PlaceholderScreen screen={1} eyebrow={t('nav.section.overview')} title={t('demo.guide.title')} summary={t('demo.guide.summary')} />
}
