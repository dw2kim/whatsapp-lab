import { BOT_SPRITE, spriteFor } from '../sprites'

const COLORS: Record<string, string> = { '#': 'var(--g0)', o: 'var(--g1)', '-': 'var(--g3)' }

/** Decoration only: the name is always written next to it. */
export function Avatar({ userId, bot = false, asleep = false, size = 48 }:
  { userId: string; bot?: boolean; asleep?: boolean; size?: number }) {
  const sprite = bot ? BOT_SPRITE : spriteFor(userId)
  return (
    <svg className={asleep ? 'avatar asleep' : 'avatar'} width={size} height={size} viewBox="0 0 12 12"
      shapeRendering="crispEdges" aria-hidden="true">
      {sprite.flatMap((row, y) => [...row].map((c, x) =>
        c === '.' ? null : <rect key={`${x}-${y}`} x={x} y={y} width="1" height="1" fill={COLORS[c]} />))}
    </svg>
  )
}
