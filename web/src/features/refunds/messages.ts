import { defineMessages } from '@/i18n/define'

/** English messages of the refunds feature; keys are used as t('refunds.<key>'). */
export const messages = defineMessages('refunds', {
  title: 'Refunds',
  eyebrow: 'Commerce',
  nav: 'Refunds',
  summary: 'Customer refunds from returns and webhooks: method, payee, approval and payment.',
  empty: 'No refunds yet.',
  'col.number': 'Refund',
  'col.order': 'Order',
  'col.method': 'Method',
  'col.total': 'Total',
  'col.state': 'State',
  payeeName: 'Payee name',
  save: 'Save',
  submit: 'Submit for approval',
})
