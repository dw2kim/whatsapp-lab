/** "9:41", in the visitor's own time. */
export function time(at: string | Date): string {
  const d = new Date(at)
  return `${d.getHours()}:${String(d.getMinutes()).padStart(2, '0')}`
}

/** What getLastSeen said, for people. Undefined: not asked yet. */
export function seen(lastSeen: string | null | undefined, now = new Date()): string {
  if (lastSeen === undefined) return ''
  if (lastSeen === null) return 'never seen'
  if (lastSeen === 'ONLINE') return 'ONLINE'
  const d = new Date(lastSeen)
  return d.toDateString() === now.toDateString() ? `seen ${time(d)}` : `seen ${d.getMonth() + 1}/${d.getDate()}`
}
