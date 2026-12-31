import { expect, test } from 'vitest'
import { seen } from './when'

const now = new Date(2026, 11, 30, 18, 0)

test('seen: online, never, today, another day, not known yet', () => {
  expect(seen('ONLINE', now)).toBe('ONLINE')
  expect(seen(null, now)).toBe('never seen')
  expect(seen(undefined, now)).toBe('')
  expect(seen(new Date(2026, 11, 30, 9, 41).toISOString(), now)).toBe('seen 9:41')
  expect(seen(new Date(2026, 11, 29, 9, 5).toISOString(), now)).toBe('seen 12/29')
})
