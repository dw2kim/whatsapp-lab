import { type FormEvent, useId, useState } from 'react'
import { cleanName, MAX_NAME } from '../names'
import { isComposing } from './keys'

/** Asks for a name in place, no pop-up. */
export function NameForm({ label, button, onName, onCancel }:
  { label: string; button: string; onName: (name: string) => void; onCancel?: () => void }) {
  const [text, setText] = useState('')
  const [empty, setEmpty] = useState(false)
  const id = useId()

  function submit(e: FormEvent) {
    e.preventDefault()
    if (cleanName(text)) onName(text)
    else setEmpty(true)
  }

  return (
    <form className="name-form" onSubmit={submit}>
      <label htmlFor={id}>{label}</label>
      <input id={id} value={text} autoFocus autoComplete="off" spellCheck={false} maxLength={MAX_NAME * 2}
        aria-describedby={empty ? `${id}-empty` : undefined} aria-invalid={empty}
        onChange={(e) => { setText(e.target.value); setEmpty(false) }}
        onKeyDown={(e) => { if (e.key === 'Enter' && isComposing(e)) e.preventDefault() }} />
      {empty && <p id={`${id}-empty`} role="alert">Type at least one letter.</p>}
      <div className="buttons">
        <button className="main">{button}</button>
        {onCancel && <button type="button" onClick={onCancel}>CANCEL</button>}
      </div>
    </form>
  )
}
