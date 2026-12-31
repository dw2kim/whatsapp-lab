import { expect, test } from 'vitest'
import { BOT_SPRITE, spriteFor } from './sprites'

const ids = Array.from({ length: 200 }, (_, i) => `ana#${1000 + i}`)

test('the same id always gets the same character', () => {
  expect(spriteFor('ana#4821')).toBe(spriteFor('ana#4821'))
})

test('200 ids use all 6 characters, each 12 by 12', () => {
  const used = new Set(ids.map(spriteFor))
  expect(used.size).toBe(6)
  for (const sprite of [...used, BOT_SPRITE]) {
    expect(sprite).toHaveLength(12)
    for (const row of sprite) expect(row).toMatch(/^[.#o-]{12}$/)
  }
})
