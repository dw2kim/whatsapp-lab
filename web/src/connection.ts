/** "stored" = the server answered SUCCESS: the message is safe. */
export type Message = {
  key: string
  id: number | null
  chatId: number
  senderId: string
  body: string
  at: string
  state: 'sending' | 'stored' | 'failed'
  reason?: string
}
export type Chat = { id: number; participants: string[] }
export type UserState = {
  userId: string
  status: 'connecting' | 'online' | 'offline' | 'refused'
  reason?: string
  chats: Chat[]
  messages: Message[]
  /** "ONLINE", a time, or null: never seen. */
  lastSeen: Record<string, string | null>
}

const RETRY_SECONDS = [1, 2, 4, 8, 10]
/** The server pings every 10 s, so this is two missed pings. */
const SILENCE_MS = 25_000
const NOT_CONNECTED = 'not connected'

type WaitingChat = { other: string; resolve: (chatId: number) => void; reject: (e: Error) => void }

/** One user: their WebSocket and everything they know. The browser version of client/ChatClient.java. */
export class Connection {
  onSynced?: () => void
  /** New messages from others, once each. */
  onMessage?: (m: Message) => void
  /** The server deleted this chat (the demo keeps things for a day). */
  onChatGone?: (other: string) => void

  private current: UserState
  private listeners = new Set<() => void>()
  private socket: WebSocket | null = null
  private wanted = false
  private tries = 0
  private retryTimer?: ReturnType<typeof setTimeout>
  private silenceTimer?: ReturnType<typeof setTimeout>
  private lastHeard = 0
  private keys = 0

  // Replies carry no id, but they come in the order we asked: one waiting line per command.
  private waitingMessages: string[] = []
  private waitingChats: WaitingChat[] = []

  // Step 7: "synced" says we have everything up to base; live = messages pushed after that.
  private base = -1
  private live = 0
  private syncing = false

  /** One chat per pair: old chat id -> the newer chat that took its place. */
  private replacedBy = new Map<number, number>()

  constructor(
    userId: string,
    private readonly url: string,
    private readonly open: (url: string) => WebSocket = (u) => new WebSocket(u),
  ) {
    this.current = { userId, status: 'offline', chats: [], messages: [], lastSeen: {} }
  }

  /** A new object on every change. */
  get state(): UserState {
    return this.current
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  goOnline() {
    if (this.wanted) return
    this.wanted = true
    this.tries = 0
    this.connect()
  }

  goOffline() {
    this.wanted = false
    this.disconnect()
    this.change({ status: 'offline', reason: undefined, lastSeen: {} })
  }

  /** The tab or the network came back: do not wait for the next try. */
  wake() {
    if (!this.wanted) return
    const asleep = this.socket !== null && Date.now() - this.lastHeard >= SILENCE_MS
    if (this.socket === null || asleep) {
      this.tries = 0
      this.connect()
    }
  }

  createChat(other: string): Promise<number> {
    return new Promise((resolve, reject) => {
      if (this.current.status !== 'online') {
        reject(new Error(NOT_CONNECTED))
        return
      }
      this.waitingChats.push({ other, resolve, reject })
      this.tell({ type: 'createChat', name: '', participants: [other] })
    })
  }

  send(chatId: number, body: string) {
    const key = `mine-${++this.keys}`
    const at = new Date().toISOString()
    this.addMessage({ key, id: null, chatId, senderId: this.current.userId, body, at, state: 'sending' })
    this.transmit(key)
  }

  retry(key: string) {
    if (this.current.messages.some((m) => m.key === key && m.state === 'failed')) this.transmit(key)
  }

  askLastSeen(userId: string) {
    if (this.current.status === 'online') this.tell({ type: 'getLastSeen', targetUserId: userId })
  }

  // --- the socket ---

  private connect() {
    this.disconnect()
    this.change({ status: 'connecting', reason: undefined, lastSeen: {} })
    const socket = this.open(`${this.url}?userId=${encodeURIComponent(this.current.userId)}&clientId=web`)
    this.socket = socket
    this.heard()
    socket.onmessage = (e) => {
      if (socket !== this.socket) return
      this.heard()
      this.receive(JSON.parse(e.data))
    }
    socket.onclose = (e) => {
      if (socket !== this.socket) return
      this.disconnect()
      if (e.code === 1008) {
        this.wanted = false
        this.change({ status: 'refused', reason: e.reason || 'the server said no', lastSeen: {} })
      } else {
        this.connectLater()
      }
    }
  }

  private connectLater() {
    this.change({ status: 'connecting', lastSeen: {} })
    const wait = RETRY_SECONDS[Math.min(this.tries++, RETRY_SECONDS.length - 1)]
    this.retryTimer = setTimeout(() => this.connect(), wait * 1000)
  }

  /** Forgets the socket. Whatever still waits for an answer will not get one. */
  private disconnect() {
    clearTimeout(this.retryTimer)
    clearTimeout(this.silenceTimer)
    const socket = this.socket
    this.socket = null
    socket?.close()
    this.base = -1
    this.live = 0
    this.syncing = false
    const messages = this.waitingMessages.splice(0)
    const chats = this.waitingChats.splice(0)
    for (const key of messages) this.changeMessage(key, { state: 'failed', reason: NOT_CONNECTED })
    for (const chat of chats) chat.reject(new Error(NOT_CONNECTED))
  }

  private heard() {
    this.lastHeard = Date.now()
    clearTimeout(this.silenceTimer)
    this.silenceTimer = setTimeout(() => {
      this.disconnect()
      this.connectLater()
    }, SILENCE_MS)
  }

  private tell(command: object) {
    this.socket?.send(JSON.stringify(command))
  }

  private transmit(key: string) {
    const message = this.current.messages.find((m) => m.key === key)!
    if (this.current.status !== 'online') {
      this.changeMessage(key, { state: 'failed', reason: NOT_CONNECTED })
      return
    }
    this.waitingMessages.push(key)
    this.changeMessage(key, { state: 'sending', reason: undefined })
    this.tell({ type: 'sendMessage', chatId: message.chatId, body: message.body })
  }

  // --- what the server says ---

  private receive(c: any) {
    this.count(c)
    const ok = c.status === 'SUCCESS'
    switch (c.type) {
      case 'ping':
        this.tell({ type: 'pong' })
        break
      case 'synced':
        this.tries = 0
        this.change({ status: 'online' })
        this.onSynced?.()
        break
      case 'chatUpdate':
        this.addChat({ id: c.chatId, participants: c.participants })
        break
      case 'newMessage':
        this.newMessage(c)
        break
      case 'createChat': {
        const waiting = this.waitingChats.shift()
        if (!waiting) break
        if (ok) {
          this.addChat({ id: c.chatId, participants: [this.current.userId, waiting.other] })
          waiting.resolve(c.chatId)
        } else {
          waiting.reject(new Error(c.reason))
        }
        break
      }
      case 'sendMessage': {
        const key = this.waitingMessages.shift()
        if (!key) break
        this.changeMessage(key, ok ? { id: c.messageId, state: 'stored' } : { state: 'failed', reason: c.reason })
        if (c.reason === 'chat not found') this.chatGone(key)
        break
      }
      case 'getLastSeen':
        if (ok) this.change({ lastSeen: { ...this.current.lastSeen, [c.targetUserId]: c.lastSeen } })
        break
    }
  }

  /** Step 7: did we miss a push? Every newMessage has a number, also our own echo and duplicates. */
  private count(c: any) {
    const userSeq: number = c.userSeq ?? -1
    if (c.type === 'synced') {
      this.base = userSeq
      this.live = 0
      this.syncing = false
    } else if (userSeq < 0) {
      return                                               // no number: nothing to compare
    } else if (c.type === 'ping') {
      if (userSeq !== this.base + this.live) this.sync()
    } else if (this.base >= 0) {
      if (userSeq > this.base) this.live++
      else this.sync()                                     // the counter started again
    }
  }

  private sync() {
    if (this.syncing) return
    this.syncing = true
    this.tell({ type: 'sync' })
  }

  private newMessage(c: any) {
    const chatId = this.replacedBy.get(c.chatId) ?? c.chatId
    const mine = c.senderId === this.current.userId
    if (!this.current.messages.some((m) => m.id === c.messageId)) {
      // The chatUpdate can get lost. All chats on this page are between two users.
      if (!mine && !this.current.chats.some((chat) => chat.id === chatId)) {
        this.addChat({ id: chatId, participants: [this.current.userId, c.senderId] })
      }
      const message: Message = {
        key: `id-${c.messageId}`, id: c.messageId, chatId, senderId: c.senderId,
        body: c.body, at: c.createdAt, state: 'stored',
      }
      this.addMessage(message)
      if (!mine) this.onMessage?.(message)
    }
    this.tell({ type: 'ack', messageId: c.messageId })     // duplicates too: the first ack got lost
  }

  private chatGone(key: string) {
    const chatId = this.current.messages.find((m) => m.key === key)?.chatId
    const chat = this.current.chats.find((c) => c.id === chatId)
    if (chat) this.onChatGone?.(this.other(chat))
  }

  /** One chat per pair: the newest counts, and takes over the messages of the one before. */
  private addChat(chat: Chat) {
    const before = this.current.chats.find((c) => this.other(c) === this.other(chat))
    if (before && before.id >= chat.id) {
      if (before.id > chat.id) this.replacedBy.set(chat.id, before.id)
      return
    }
    if (before) {
      for (const [from, to] of this.replacedBy) if (to === before.id) this.replacedBy.set(from, chat.id)
      this.replacedBy.set(before.id, chat.id)
    }
    this.change({
      chats: before ? this.current.chats.map((c) => (c === before ? chat : c)) : [...this.current.chats, chat],
      messages: before
        ? this.current.messages.map((m) => (m.chatId === before.id ? { ...m, chatId: chat.id } : m))
        : this.current.messages,
    })
  }

  private other(chat: Chat): string {
    return otherIn(chat, this.current.userId)
  }

  // --- state ---

  private addMessage(message: Message) {
    this.change({ messages: [...this.current.messages, message] })
  }

  private changeMessage(key: string, patch: Partial<Message>) {
    this.change({ messages: this.current.messages.map((m) => (m.key === key ? { ...m, ...patch } : m)) })
  }

  private change(patch: Partial<UserState>) {
    this.current = { ...this.current, ...patch }
    for (const listener of [...this.listeners]) listener()
  }
}

export function otherIn(chat: Chat, userId: string): string {
  return chat.participants.find((p) => p !== userId) ?? userId
}
