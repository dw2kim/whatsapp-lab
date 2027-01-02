import { expect, test } from 'vitest'
import { cleanName, shortName, withNumber } from './names'

const letters = (s: string) => [...s].length

test('cleanName removes # and spare spaces', () => {
  expect(cleanName('  ana  b ')).toBe('ana b')
  expect(cleanName('a#b')).toBe('ab')
  expect(cleanName('\uBBFC\uC9C0')).toBe('\uBBFC\uC9C0')
})

test('cleanName refuses a name with nothing to see', () => {
  for (const nothing of ['', '   ', '#', '\u200B', '\u200D', '\u0000']) {
    expect(cleanName(nothing)).toBeNull()
  }
})

test('cleanName cuts to 20 and never splits an emoji', () => {
  expect(cleanName('x'.repeat(30))).toBe('x'.repeat(20))
  expect(cleanName('\u{1F600}'.repeat(25))).toBe('\u{1F600}'.repeat(20))
})

test('with the number a name always fits the server limit of 40', () => {
  const family = '\u{1F468}\u200D\u{1F469}\u200D\u{1F467}\u200D\u{1F466}'      // one emoji, 7 code points
  const name = cleanName(family.repeat(20))!
  expect(name).toBe(family.repeat(4))
  expect(letters(withNumber(name))).toBeLessThanOrEqual(40)
})

test('cleanName drops what the server or encodeURIComponent cannot take', () => {
  expect(cleanName('a\u0000b\u202Ec')).toBe('abc')
  expect(cleanName('a\uD83D')).toBe('a')                       // half an emoji
})

test('withNumber adds 100000 to 999999', () => {
  expect(withNumber('ana', () => 0)).toBe('ana#100000')
  expect(withNumber('ana', () => 0.9999999)).toBe('ana#999999')
})

test('shortName is the name without its number', () => {
  expect(shortName('ana#482193')).toBe('ana')
  expect(shortName('ana b 2#482193')).toBe('ana b 2')
  expect(shortName('bob')).toBe('bob')                         // from the terminal client: no number
})
