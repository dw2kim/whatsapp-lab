/** What a person sees as characters. The number is added after this. */
export const MAX_NAME = 20
/** The server takes 40 code points, "#4821" included. One emoji can be 7 of them. */
const MAX_CODE_POINTS = 35

/** Null: nothing left to show. */
export function cleanName(input: string): string | null {
  const text = input
    .replace(/#/g, '')
    // Invisible characters and halves of an emoji. Not U+200D: it holds joined emoji together.
    .replace(/(?!\u200D)[\p{Cc}\p{Cf}\p{Cs}]/gu, '')
    .replace(/\s+/g, ' ')
    .trim()
  let name = ''
  let count = 0
  for (const { segment } of new Intl.Segmenter().segment(text)) {
    if (++count > MAX_NAME || [...name + segment].length > MAX_CODE_POINTS) break
    name += segment
  }
  name = name.trim()
  return /[^\s\p{C}]/u.test(name) ? name : null
}

/** "ana" -> "ana#4821", so that two visitors called ana are two users. */
export function withNumber(name: string, random: () => number = Math.random): string {
  return `${name}#${1000 + Math.floor(random() * 9000)}`
}

/** "ana#4821" -> "ana", where there is no room or need for the number. */
export function shortName(userId: string): string {
  return userId.replace(/#\d+$/, '')
}
