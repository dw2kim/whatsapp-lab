/** Shift+Enter is a new line. While composing (Korean, Japanese), Enter only finishes the character. */
export function sends(e: { key: string; shiftKey: boolean; isComposing: boolean }): boolean {
  return e.key === 'Enter' && !e.shiftKey && !e.isComposing
}

/** Safari ends the composing just before this Enter; only the old key code 229 still tells. */
export function isComposing(e: { nativeEvent: KeyboardEvent }): boolean {
  return e.nativeEvent.isComposing || e.nativeEvent.keyCode === 229
}
