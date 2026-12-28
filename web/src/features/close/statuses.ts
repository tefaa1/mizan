import { defineStatuses } from '@/components/kit/status'

export const PERIOD_STATUS = defineStatuses({
  OPEN: { tone: 'info', label: 'close.period.OPEN' },
  SOFT_CLOSED: { tone: 'progress', label: 'close.period.SOFT_CLOSED' },
  CLOSED: { tone: 'positive', label: 'close.period.CLOSED' },
  REOPENED: { tone: 'caution', label: 'close.period.REOPENED' },
})

export const TASK_STATE = defineStatuses({
  NOT_STARTED: { tone: 'neutral', label: 'close.task.NOT_STARTED' },
  IN_PROGRESS: { tone: 'progress', label: 'close.task.IN_PROGRESS' },
  DONE: { tone: 'positive', label: 'close.task.DONE' },
  BLOCKED: { tone: 'negative', label: 'close.task.BLOCKED' },
  WAIVED: { tone: 'caution', label: 'close.task.WAIVED' },
})

export const CHECK_STATUS = defineStatuses({
  PASS: { tone: 'positive', label: 'close.check.PASS' },
  FAIL: { tone: 'negative', label: 'close.check.FAIL' },
  WARN: { tone: 'caution', label: 'close.check.WARN' },
  PENDING: { tone: 'progress', label: 'close.check.PENDING' },
  NOT_APPLICABLE: { tone: 'neutral', label: 'close.check.NOT_APPLICABLE' },
})

export const RECURRING_STATE = defineStatuses({
  DRAFT: { tone: 'neutral', label: 'close.recurring.DRAFT' },
  ACTIVE: { tone: 'positive', label: 'close.recurring.ACTIVE' },
  RETIRED: { tone: 'caution', label: 'close.recurring.RETIRED' },
})
