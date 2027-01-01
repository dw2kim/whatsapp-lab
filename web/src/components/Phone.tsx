import { type FormEvent, type KeyboardEvent, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { type Connection, type Message, otherIn } from '../connection'
import { shortName } from '../names'
import { seen, time } from '../when'
import { Avatar } from './Avatar'
import { isComposing, sends } from './keys'

const MAX_BODY = 500
const ASK_EVERY_MS = 5_000

type Props = {
  user: Connection
  botId: string | undefined
  /** The other user of the open chat. */
  open: string | undefined
  unread: (other: string) => number
  hidden: boolean
  /** Above 0, and on every change: put the focus here. */
  takesFocus: number
  onOpen: (other: string) => void
}

export function Phone({ user, botId, open, unread, hidden, takesFocus, onOpen }: Props) {
  const { userId, status, reason, chats, messages, lastSeen } = user.state
  const chat = chats.find((c) => otherIn(c, userId) === open)
  const online = status === 'online'
  const [wasOnline, setWasOnline] = useState(online)
  if (online && !wasOnline) setWasOnline(true)
  /** Was the last time we were not online the visitor's own wish? */
  const [byChoice, setByChoice] = useState(false)
  if (status === 'offline' && !byChoice) setByChoice(true)
  if (online && byChoice) setByChoice(false)

  const phone = useRef<HTMLElement>(null)
  useEffect(() => {
    if (takesFocus > 0) phone.current?.focus()
  }, [takesFocus])

  // The server does not tell us who comes and goes, so ask.
  const others = JSON.stringify(chats.map((c) => otherIn(c, userId)))
  useEffect(() => {
    if (!online) return
    const ask = () => (JSON.parse(others) as string[]).forEach((other) => user.askLastSeen(other))
    ask()
    const timer = setInterval(ask, ASK_EVERY_MS)
    return () => clearInterval(timer)
  }, [user, online, others])

  return (
    <section className="phone" ref={phone} tabIndex={-1} hidden={hidden} aria-label={`Phone of ${userId}`}>
      <header>
        <span className="lcd"><Avatar userId={userId} asleep={status === 'offline'} size={36} /></span>
        <div className="who">
          <h2 title={userId}>{userId}</h2>
          <p className={online ? 'status on' : 'status'} role="status">
            {{ online: 'ONLINE', offline: 'OFFLINE', connecting: 'CONNECTING...', refused: 'NOT CONNECTED' }[status]}
          </p>
        </div>
        {/* One button, so that the keyboard stays on it. */}
        {status !== 'refused' && (
          <button className={status === 'offline' ? 'tiny main' : 'tiny'}
            onClick={() => (status === 'offline' ? user.goOnline() : user.goOffline())}>
            {status === 'offline' ? 'GO ONLINE' : 'GO OFFLINE'}
          </button>
        )}
      </header>

      <div className="screen">
        {chats.length > 0 && (
          <ul className="chats" aria-label="Chats">
            {chats.map((c) => {
              const other = otherIn(c, userId)
              const count = unread(other)
              return (
                <li key={other}>
                  <button aria-current={c === chat} onClick={() => onOpen(other)}>
                    <Avatar userId={other} bot={other === botId} size={24} />
                    <span className="name">{other}</span>
                    {count > 0 && <span className="unread">{count}<span className="sr"> new</span></span>}
                    <span className="seen">{seen(lastSeen[other])}</span>
                  </button>
                </li>
              )
            })}
          </ul>
        )}

        {status === 'refused' ? (
          <div className="notice" role="alert">
            <Avatar userId={userId} asleep size={72} />
            <p>{reason}</p>
            <button className="main" onClick={() => user.goOnline()}>TRY AGAIN</button>
          </div>
        ) : !online && !wasOnline && status === 'connecting' ? (
          <div className="notice" role="status">
            <Avatar userId={userId} size={72} />
            <p>Waking up the server...</p>
          </div>
        ) : chat ? (
          <Messages key={open} userId={userId} botId={botId} hidden={hidden} online={online}
            messages={messages.filter((m) => m.chatId === chat.id)} onRetry={(key) => user.retry(key)} />
        ) : (
          <div className="notice">
            <Avatar userId={userId} size={72} asleep={!online} />
            <p>No chats yet.</p>
          </div>
        )}

        {status === 'offline' && <p className="banner">zzz... offline</p>}
        {status === 'connecting' && wasOnline &&
          <p className="banner">{byChoice ? 'Connecting...' : 'Connection lost. Trying again...'}</p>}
      </div>

      <Input online={online} ready={online && !!chat} to={open} onSend={(body) => chat && user.send(chat.id, body)} />
    </section>
  )
}

function Messages({ userId, botId, messages, hidden, online, onRetry }: {
  userId: string
  botId: string | undefined
  messages: Message[]
  hidden: boolean
  online: boolean
  onRetry: (key: string) => void
}) {
  const box = useRef<HTMLDivElement>(null)
  const atEnd = useRef(true)
  const last = messages[messages.length - 1]
  const justSent = last?.senderId === userId && last.state === 'sending'

  // Stay at the newest message, unless the reader scrolled up. What they send themselves they want to see.
  useLayoutEffect(() => {
    if (box.current && !hidden && (atEnd.current || justSent)) box.current.scrollTop = box.current.scrollHeight
  }, [messages.length, last?.state, justSent, hidden, online])

  // A new row in the chat list, or a phone keyboard: the box gets smaller, the end must stay in sight.
  useEffect(() => {
    const resized = new ResizeObserver(([{ target }]) => {
      if (atEnd.current) target.scrollTop = target.scrollHeight
    })
    resized.observe(box.current!)
    return () => resized.disconnect()
  }, [])

  return (
    <div className="messages" ref={box} role="log" aria-label="Messages" tabIndex={0}
      onScroll={(e) => {
        const b = e.currentTarget
        if (b.clientHeight > 0) atEnd.current = b.scrollHeight - b.scrollTop - b.clientHeight < 24
      }}>
      {messages.length === 0 && <p className="nothing">Say hi!</p>}
      {messages.map((m) => (
        <div key={m.key} className={m.senderId === userId ? 'message mine' : 'message'}>
          {/* Hidden from screen readers: the text below already starts with who wrote it. */}
          <div className="from" aria-hidden="true">
            <Avatar userId={m.senderId} bot={m.senderId === botId} size={24} />
            <span className="name">{shortName(m.senderId)}</span>
          </div>
          <div className="bubble">
            <p dir="auto"><span className="sr">{m.senderId === userId ? 'You: ' : `${m.senderId}: `}</span>{m.body}</p>
            <div className="meta">
              <span>{time(m.at)}</span>
              {m.senderId === userId && m.state === 'stored' && <Tick />}
              {m.state === 'sending' && <span>sending...</span>}
            </div>
            {m.state === 'failed' && (
              <button className="failed" disabled={!online} onClick={() => onRetry(m.key)}>
                not sent{m.reason && m.reason !== 'not connected' ? ` (${m.reason})` : ''} - try again
              </button>
            )}
          </div>
        </div>
      ))}
    </div>
  )
}

/** One tick: the server has stored it. */
function Tick() {
  return (
    <>
      <svg width="14" height="12" viewBox="0 0 7 6" shapeRendering="crispEdges" aria-hidden="true">
        {[[0, 3], [1, 4], [2, 5], [3, 4], [4, 3], [5, 2], [6, 1]].map(([x, y]) =>
          <rect key={x} x={x} y={y - 1} width="1" height="2" fill="currentColor" />)}
      </svg>
      <span className="sr">stored</span>
    </>
  )
}

function Input({ online, ready, to, onSend }:
  { online: boolean; ready: boolean; to: string | undefined; onSend: (body: string) => void }) {
  /** One draft per chat. */
  const [drafts, setDrafts] = useState<Record<string, string>>({})
  const text = drafts[to ?? ''] ?? ''
  const setText = (draft: string) => setDrafts((all) => ({ ...all, [to ?? '']: draft }))
  const field = useRef<HTMLTextAreaElement>(null)

  function submit(e: FormEvent | KeyboardEvent) {
    e.preventDefault()
    const body = text.replace(/\u0000/g, '').trim()
    if (!ready || !body) return
    onSend(body)
    setText('')
    field.current?.focus()
  }

  return (
    <form className="input" onSubmit={submit}>
      <textarea ref={field} rows={1} value={text} maxLength={MAX_BODY} disabled={!ready} enterKeyHint="send"
        aria-label={to ? `Message to ${to}` : 'Message'}
        placeholder={ready ? 'type a message...' : online ? '' : 'you are offline'}
        onChange={(e) => setText(e.target.value)}
        onKeyDown={(e) => {
          if (sends({ key: e.key, shiftKey: e.shiftKey, isComposing: isComposing(e) })) submit(e)
        }} />
      <button className="main" disabled={!ready || !text.trim()} aria-label="Send">&gt;</button>
    </form>
  )
}
