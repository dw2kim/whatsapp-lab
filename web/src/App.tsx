import { useEffect, useState, useSyncExternalStore } from 'react'
import { type Connection, otherIn } from './connection'
import { firstToOpen, type Lab, MAX_USERS, waitingFor } from './lab'
import { Avatar } from './components/Avatar'
import { NameForm } from './components/NameForm'
import { Phone } from './components/Phone'
import { Start } from './components/Start'

const REPO = 'https://github.com/dw2kim/whatsapp-lab'
const narrow = window.matchMedia('(max-width: 799px)')
const idOf = (c: Connection) => c.state.userId

export default function App({ lab }: { lab: Lab }) {
  useSyncExternalStore(lab.subscribe, () => lab.version)
  const isNarrow = useSyncExternalStore(
    (changed) => {
      narrow.addEventListener('change', changed)
      return () => narrow.removeEventListener('change', changed)
    },
    () => narrow.matches,
  )
  /** User -> the other user of the chat they picked. Before that, see firstToOpen. */
  const [opened, setOpened] = useState<Record<string, string>>({})
  /** "user other" -> how many messages of the other this phone has shown. */
  const [read, setRead] = useState<Record<string, number>>({})
  const [tab, setTab] = useState<string>()
  /** Where the keyboard goes next, when the button that was pressed is gone. count: also twice the same phone. */
  const [focus, setFocus] = useState<{ phone?: string; count: number }>({ count: 0 })
  const [naming, setNaming] = useState(false)
  const [cancelled, setCancelled] = useState(false)

  const { users, bot } = lab
  const active = users.find((u) => idOf(u) === tab) ?? users[0]
  const hidden = (u: Connection) => isNarrow && u !== active

  const openIn = (u: Connection) => opened[idOf(u)] ?? firstToOpen(u, bot ? idOf(bot) : undefined)
  const incoming = (u: Connection, other: string) => u.state.messages.filter((m) => m.senderId === other).length
  const unread = (u: Connection, other: string) =>
    !hidden(u) && openIn(u) === other ? 0 : incoming(u, other) - (read[`${idOf(u)} ${other}`] ?? 0)
  const unreadIn = (u: Connection) => u.state.chats.reduce((n, c) => n + unread(u, otherIn(c, idOf(u))), 0)

  // What is on the screen now is read.
  useEffect(() => {
    const changes: Record<string, number> = {}
    for (const u of users) {
      const other = openIn(u)
      if (!other || hidden(u)) continue
      const key = `${idOf(u)} ${other}`
      const count = incoming(u, other)
      if (read[key] !== count) changes[key] = count
    }
    if (Object.keys(changes).length > 0) setRead((r) => ({ ...r, ...changes }))
  })

  // A laptop that wakes up, or a phone that is back in the network: do not wait for the next try.
  useEffect(() => {
    const wake = () => {
      if (document.visibilityState === 'visible') lab.everybody().forEach((c) => c.wake())
    }
    document.addEventListener('visibilitychange', wake)
    window.addEventListener('online', wake)
    return () => {
      document.removeEventListener('visibilitychange', wake)
      window.removeEventListener('online', wake)
    }
  }, [lab])

  function add(name: string) {
    const second = users.length === 1
    const user = lab.addUser(name)
    if (!user) return
    if (second) setOpened({})                              // the chat between the two opens, also if the bot's was picked
    setNaming(false)
    setTab(idOf(user))
    focusOn(user)
  }

  function focusOn(user: Connection) {
    setFocus(({ count }) => ({ phone: idOf(user), count: count + 1 }))
  }

  function addBot() {
    lab.addBot()
    focusOn(active)
  }

  function leave() {
    lab.leave()
    setOpened({})
    setRead({})
    setTab(undefined)
    setNaming(false)
  }

  const first = users.length === 1
  const more = (users.length < MAX_USERS || !bot) && (
    <aside className={first ? 'more first' : 'more'}>
      {naming ? (
        <NameForm label="Name of the next user?" button="ADD" onName={add} onCancel={() => { setNaming(false); setCancelled(true) }} />
      ) : (
        <>
          {first && !bot && <p>You need somebody to talk to. Be two people at once!</p>}
          {users.length < MAX_USERS && (
            <button className={first ? 'main big' : ''} autoFocus={cancelled}
              onClick={() => { setNaming(true); setCancelled(false) }}>
              + ADD {first ? 'A SECOND' : 'ANOTHER'} USER
            </button>
          )}
          {!bot && <button onClick={addBot}>CHAT WITH A BOT</button>}
        </>
      )}
    </aside>
  )

  return (
    <>
      <header className="top">
        <h1>WHATSAPP LAB</h1>
        <p>Send a message to somebody who is offline. It still arrives.</p>
      </header>

      <main>
        {users.length === 0 ? <Start onName={add} /> : (
          <>
            {isNarrow && users.length > 1 && (
              <nav className="tabs" aria-label="Phones">
                {users.map((u) => (
                  <button key={idOf(u)} aria-current={u === active} onClick={() => setTab(idOf(u))}>
                    <span className="name">{idOf(u)}</span>
                    {unreadIn(u) > 0 && <span className="dot"><span className="sr">new messages</span></span>}
                  </button>
                ))}
              </nav>
            )}

            <div className="phones">
              {users.map((u) => (
                <Phone key={idOf(u)} user={u} botId={bot ? idOf(bot) : undefined} open={openIn(u)}
                  unread={(other) => unread(u, other)} hidden={hidden(u)} takesFocus={focus.phone === idOf(u) ? focus.count : 0}
                  onOpen={(other) => setOpened((o) => ({ ...o, [idOf(u)]: other }))} />
              ))}

              {first && more}
            </div>

            <Hints users={users} bot={bot} everybody={lab.everybody()} />
            {!first && more}
          </>
        )}
      </main>

      <footer>
        {users.length > 0 && <button className="tiny" onClick={leave}>START OVER</button>}
        <p>Messages are deleted after a day. <a href={REPO}>How it works, on GitHub</a></p>
      </footer>
    </>
  )
}

/** Under the phones: what is waiting for whom, or what to try next. */
function Hints({ users, bot, everybody }: { users: Connection[]; bot: Connection | null; everybody: Connection[] }) {
  const waiting = everybody
    .map((c) => ({ c, n: waitingFor(c, everybody.filter((o) => o !== c)) }))
    .filter(({ n }) => n > 0)
  const asleep = users.find((u) => u.state.status === 'offline')
  const allOnline = users.every((u) => u.state.status === 'online')
  return (
    <div className="hints" role="status">
      {waiting.map(({ c, n }) => (
        <p key={idOf(c)} className="waiting">
          <Avatar userId={idOf(c)} bot={c === bot} asleep size={36} />
          <span>{n === 1 ? '1 message is' : `${n} messages are`} waiting in {idOf(c)}'s inbox</span>
        </p>
      ))}
      {bot?.state.status === 'refused' && (
        <p>The bot cannot come: {bot.state.reason} <button className="tiny" onClick={() => bot.goOnline()}>TRY AGAIN</button></p>
      )}
      {waiting.length === 0 && users.length > 1 && allOnline && (
        <p>Try this: press GO OFFLINE on one phone, then write to it from the other.</p>
      )}
      {waiting.length === 0 && users.length > 1 && asleep && (
        <p>{idOf(asleep)} is offline. Write to them now!</p>
      )}
      {waiting.length > 0 && asleep && <p>Press GO ONLINE: everything arrives.</p>}
      {users.length > 1 && <p className="small">One tick = the server has stored the message. It will arrive.</p>}
    </div>
  )
}
