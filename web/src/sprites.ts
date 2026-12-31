// 2D characters, 12 by 12: # outline, o dark, - light, . nothing.
// Only the left half is drawn here; the right half is its mirror image.

const mirror = (half: string) => half.trim().split(/\s+/).map((row) => row + [...row].reverse().join(''))

const SPRITES = [
  // long hair
  mirror(`..####  .#oooo  #ooooo  #oo---  #o-#--  #o----  #o---#  #oo---  .#o###  .#-ooo  ..#ooo  ..##.#`),
  // cap
  mirror(`...###  ..#ooo  .#oooo  ######  ..#---  ..#-#-  ..#---  ..#--#  .#####  #--ooo  ###ooo  ..##.#`),
  // cat
  mirror(`.#....  #o#...  #oo###  #ooooo  #o-#oo  #ooooo  ##oo-#  #ooo--  .#####  ..#o--  ..#o--  ..##.#`),
  // ghost
  mirror(`...###  ..#---  .#----  .#-##-  .#-##-  .#----  .#---#  .#---#  .#----  .#----  .#-#--  ..#.##`),
  // frog
  mirror(`.###..  #---#.  #-#-##  #-----  #oo---  #o-###  .#----  ..####  .#o---  #oo---  #o#o--  ##.###`),
  // knight
  mirror(`....##  ...#oo  ..####  .#----  .#-###  .#####  .#-#-#  .#-#-#  ..####  .#-ooo  ##-ooo  ..##.#`),
]

export const BOT_SPRITE = mirror(`.....#  ....##  .#####  .#----  .#-##-  .#-##-  .#----  .#-#-#  .#####  #.#ooo  ###o-o  ..##.#`)

/** Always the same character for the same user. */
export function spriteFor(userId: string): string[] {
  let hash = 0
  for (const c of userId) hash = (Math.imul(hash, 31) + c.codePointAt(0)!) >>> 0
  return SPRITES[hash % SPRITES.length]
}
