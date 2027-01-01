import { expect, test } from 'vitest'
import { sends } from './keys'

test('only a plain Enter sends', () => {
  const enter = { key: 'Enter', shiftKey: false, isComposing: false }
  expect(sends(enter)).toBe(true)
  expect(sends({ ...enter, shiftKey: true })).toBe(false)
  expect(sends({ ...enter, isComposing: true })).toBe(false)   // Enter finishes a Korean character
  expect(sends({ ...enter, key: 'a' })).toBe(false)
})
