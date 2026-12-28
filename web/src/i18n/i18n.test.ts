import { describe, expect, it } from 'vitest'
import { catalog, catalogParts } from '@/i18n/catalog'
import { formatBusinessDays, formatDueIn, hasMessage, type MessageKey, t, tOr } from '@/i18n'
import { formatMessage } from '@/i18n/translate'

describe('t()', () => {
  it('returns the English message and fills in variables', () => {
    expect(t('common.cancel')).toBe('Cancel')
    expect(t('shell.persona.switched', { name: 'Laila Farouk' })).toBe('Now working as Laila Farouk')
  })

  it('formats numbers in variables with grouping', () => {
    expect(t('kit.table.countOfTotal', { shown: 1200, total: 25000 })).toBe('1,200 of 25,000 rows')
  })

  it('picks plural forms, including =0', () => {
    expect(t('kit.connector.count', { count: 0 })).toBe('No connections')
    expect(t('kit.connector.count', { count: 1 })).toBe('1 connection')
    expect(t('kit.connector.count', { count: 1250 })).toBe('1,250 connections')
    expect(t('shell.clock.submit', { count: 1 })).toBe('Advance 1 business day')
    expect(t('shell.clock.submit', { count: 5 })).toBe('Advance 5 business days')
  })

  it('keeps a missing variable visible instead of printing "undefined"', () => {
    expect(t('shell.persona.switched')).toBe('Now working as {name}')
  })

  it('returns the key itself for unknown keys, and tOr falls back', () => {
    expect(t('no.such.key' as MessageKey)).toBe('no.such.key')
    expect(tOr('no.such.key', 'Fallback {x}', { x: 1 })).toBe('Fallback 1')
    expect(hasMessage('common.cancel')).toBe(true)
    expect(hasMessage('no.such.key')).toBe(false)
  })

  it('formats business-day counts', () => {
    expect(formatBusinessDays(1)).toBe('1 business day')
    expect(formatBusinessDays(3)).toBe('3 business days')
    expect(formatDueIn(0)).toBe('Due today')
    expect(formatDueIn(2)).toBe('Due in 2 business days')
    expect(formatDueIn(-1)).toBe('Overdue by 1 business day')
  })
})

describe('formatMessage', () => {
  it('supports select and number arguments', () => {
    expect(formatMessage('{kind, select, bank {Bank line} remittance {Remittance} other {Item}}', { kind: 'bank' })).toBe('Bank line')
    expect(formatMessage('{kind, select, bank {Bank line} other {Item}}', { kind: 'claim' })).toBe('Item')
    expect(formatMessage('{n, number} orders', { n: 1412 })).toBe('1,412 orders')
  })

  it('handles nested plural inside select and # in plural branches', () => {
    expect(formatMessage('{who, select, me {You have {count, plural, one {# claim} other {# claims}}} other {They have {count} claims}}', { who: 'me', count: 2 })).toBe(
      'You have 2 claims',
    )
  })

  it('prints null and undefined values as empty text', () => {
    expect(formatMessage('a{x}b', { x: null })).toBe('ab')
  })
})

describe('message catalog', () => {
  it('has no key defined twice across features', () => {
    const seen = new Map<string, string>()
    for (const [part, messages] of Object.entries(catalogParts)) {
      for (const key of Object.keys(messages)) {
        expect(seen.get(key), `${key} in ${part} and ${seen.get(key)}`).toBeUndefined()
        seen.set(key, part)
      }
    }
    expect(seen.size).toBe(Object.keys(catalog).length)
  })

  it('namespaces every feature catalog by its folder', () => {
    for (const [part, messages] of Object.entries(catalogParts)) {
      if (part === 'shell') continue
      for (const key of Object.keys(messages)) expect(key.startsWith(`${part}.`), key).toBe(true)
    }
  })

  it('has no empty messages and balanced braces', () => {
    for (const [key, message] of Object.entries(catalog)) {
      expect(message.trim(), key).not.toBe('')
      let depth = 0
      for (const char of message) {
        if (char === '{') depth += 1
        if (char === '}') depth -= 1
        expect(depth, key).toBeGreaterThanOrEqual(0)
      }
      expect(depth, key).toBe(0)
    }
  })
})
