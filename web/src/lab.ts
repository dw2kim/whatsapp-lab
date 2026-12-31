import { runBot } from './bot'
import { type Connection, otherIn } from './connection'
import { cleanName, withNumber } from './names'
import { spriteFor } from './sprites'

export const MAX_USERS = 3
export const BOT_NAME = 'robo'
const STORAGE_KEY = 'whatsapp-lab'
const TRY_AGAIN_MS = 10_000

type Options = { connect: (userId: string) => Connection; storage: Storage | null }

/** Everybody on this page: up to 3 users, their chats with each other, and maybe the bot. */
export class Lab {
  users: Connection[] = []
  bot: Connection | null = null
  /** Goes up on every change, of a user too. For React. */
  version = 0

  private stopBot = () => {}
  private listeners = new Set<() => void>()
  /** Pairs with a createChat on its way. */
  private creating = new Set<string>()

  constructor(private readonly options: Options) {
    const saved = this.load()
    for (const userId of saved.users) this.users = [...this.users, this.start(userId)]
    if (saved.bot) this.startBot(saved.bot)
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  /** Null: no name left, or already 3 users. */
  addUser(input: string): Connection | null {
    const name = cleanName(input)
    if (!name || this.users.length >= MAX_USERS) return null
    // Another number gives another character: two phones on one page must not look the same.
    const looks = this.users.map((u) => spriteFor(u.state.userId))
    let userId = withNumber(name)
    while (looks.includes(spriteFor(userId)) || userId === this.bot?.state.userId) userId = withNumber(name)
    const user = this.start(userId)
    this.users = [...this.users, user]
    this.save()
    if (this.bot) this.createChats(this.bot)               // the bot is always last, so it creates this chat
    this.changed()
    return user
  }

  /** The same bot when called again. */
  addBot(): Connection {
    if (!this.bot) {
      this.startBot(withNumber(BOT_NAME))
      this.save()
      this.changed()
    }
    return this.bot!
  }

  /** Forget everybody, back to the start screen. */
  leave() {
    const everybody = this.everybody()
    this.users = []
    this.bot = null
    this.stopBot()
    for (const c of everybody) c.goOffline()
    this.save()
    this.changed()
  }

  everybody(): Connection[] {
    return this.bot ? [...this.users, this.bot] : this.users
  }

  private startBot(userId: string) {
    this.bot = this.start(userId)
    this.stopBot = runBot(this.bot)
  }

  private start(userId: string): Connection {
    const c = this.options.connect(userId)
    c.onSynced = () => this.createChats(c)
    c.onChatGone = (other) => this.createChat(c, other)
    c.subscribe(() => this.changed())
    c.goOnline()
    return c
  }

  /**
   * A chat with everybody who was here before. Only the later one of two creates it, so two
   * reconnects at the same moment cannot make two chats.
   */
  private createChats(c: Connection) {
    const everybody = this.everybody()
    if (c.state.status !== 'online') return
    for (const before of everybody.slice(0, Math.max(0, everybody.indexOf(c)))) {
      const other = before.state.userId
      if (!c.state.chats.some((chat) => otherIn(chat, c.state.userId) === other)) this.createChat(c, other)
    }
  }

  private createChat(c: Connection, other: string) {
    const pair = [c.state.userId, other].sort().join(' ')
    if (this.creating.has(pair)) return
    this.creating.add(pair)
    c.createChat(other).then(
      () => this.creating.delete(pair),
      () => {
        this.creating.delete(pair)
        setTimeout(() => this.createChats(c), TRY_AGAIN_MS)
      },
    )
  }

  private changed() {
    this.version++
    for (const listener of [...this.listeners]) listener()
  }

  // sessionStorage can be blocked, full, or hold anything.

  private load(): { users: string[]; bot: string | null } {
    try {
      const saved = JSON.parse(this.options.storage?.getItem(STORAGE_KEY) ?? '{}')
      const good = (id: unknown): id is string => typeof id === 'string' && /^[^#]+#\d{4}$/.test(id)
      return {
        users: Array.isArray(saved.users) ? saved.users.filter(good).slice(0, MAX_USERS) : [],
        bot: good(saved.bot) ? saved.bot : null,
      }
    } catch {
      return { users: [], bot: null }
    }
  }

  private save() {
    try {
      if (this.users.length === 0) {
        this.options.storage?.removeItem(STORAGE_KEY)
      } else {
        const users = this.users.map((u) => u.state.userId)
        this.options.storage?.setItem(STORAGE_KEY, JSON.stringify({ users, bot: this.bot?.state.userId ?? null }))
      }
    } catch {
      // Then a refresh starts fresh. Nothing else is lost.
    }
  }
}

/** The other user of the chat that opens by itself: a person first, the bot only if there is nobody else. */
export function firstToOpen(user: Connection, botId: string | undefined): string | undefined {
  const others = user.state.chats.map((chat) => otherIn(chat, user.state.userId))
  return others.find((other) => other !== botId) ?? others[0]
}

/** Messages the others stored for this user that have not arrived yet. Only while the user is offline. */
export function waitingFor(user: Connection, others: Connection[]): number {
  if (user.state.status !== 'offline') return 0
  const arrived = new Set(user.state.messages.map((m) => m.id))
  return others.flatMap(({ state }) => {
    const chat = state.chats.find((c) => otherIn(c, state.userId) === user.state.userId)
    return state.messages.filter(
      (m) => m.chatId === chat?.id && m.senderId === state.userId && m.state === 'stored' && !arrived.has(m.id))
  }).length
}
