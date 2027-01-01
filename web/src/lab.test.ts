import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { Connection } from './connection'
import { FakeSocket } from './fakeSocket'
import { firstToOpen, Lab, waitingFor } from './lab'
import { spriteFor } from './sprites'

let saved: Map<string, string>
const storage = {
  getItem: (k: string) => saved.get(k) ?? null,
  setItem: (k: string, v: string) => void saved.set(k, v),
  removeItem: (k: string) => void saved.delete(k),
} as Storage
const newLab = (s: Storage | null = storage) =>
  new Lab({ connect: (id) => new Connection(id, 'ws://x/ws', FakeSocket.open), storage: s })

const id = (c: Connection) => c.state.userId
/** The newest socket of this user. */
const socketOf = (c: Connection) =>
  FakeSocket.all.findLast((s) => s.url.includes(`userId=${encodeURIComponent(id(c))}&`))!
const synced = (c: Connection) => socketOf(c).says({ type: 'synced', userSeq: 0 })
const asked = (c: Connection) => socketOf(c).sentOf('createChat').map((x) => x.participants[0])
const settle = () => vi.advanceTimersByTimeAsync(0)

let nextChat = 1
/** Answers the oldest open createChat of a, and tells b. */
async function created(a: Connection, b: Connection) {
  const chatId = nextChat++
  const update = { type: 'chatUpdate', chatId, name: '', participants: [id(a), id(b)] }
  socketOf(a).says({ type: 'createChat', status: 'SUCCESS', chatId }, update)
  socketOf(b).says(update)
  await settle()
  return chatId
}

async function anaAndBob() {
  const lab = newLab()
  const ana = lab.addUser('ana')!
  synced(ana)
  const bob = lab.addUser('bob')!
  synced(bob)
  const chatId = await created(bob, ana)
  return { lab, ana, bob, chatId }
}

beforeEach(() => {
  vi.useFakeTimers()
  FakeSocket.all = []
  saved = new Map()
  nextChat = 1
})
afterEach(() => vi.useRealTimers())

test('a new user gets a number and goes online', () => {
  const lab = newLab()
  const ana = lab.addUser('  ana ')!
  expect(id(ana)).toMatch(/^ana#\d{6}$/)
  expect(ana.state.status).toBe('connecting')
  expect(lab.users).toEqual([ana])
  expect(lab.addUser('  ')).toBeNull()
})

test('the second user creates one chat with the first, the third creates two', async () => {
  const { lab, ana, bob } = await anaAndBob()
  expect(asked(ana)).toEqual([])
  expect(asked(bob)).toEqual([id(ana)])
  const carol = lab.addUser('carol')!
  synced(carol)
  expect(asked(carol)).toEqual([id(ana), id(bob)])
})

test('the users on one page never look the same', () => {
  for (let i = 0; i < 50; i++) {
    const lab = newLab(null)
    const looks = ['ana', 'bob', 'carol'].map((name) => spriteFor(id(lab.addUser(name)!)))
    expect(new Set(looks).size).toBe(3)
  }
})

test('a 4th user is refused', () => {
  const lab = newLab()
  for (const name of ['a', 'b', 'c']) expect(lab.addUser(name)).not.toBeNull()
  expect(lab.addUser('d')).toBeNull()
  expect(lab.users).toHaveLength(3)
})

test('synced twice, also before the reply, creates no second chat', async () => {
  const { ana, bob } = await anaAndBob()
  synced(bob)
  synced(ana)
  expect(asked(bob)).toHaveLength(1)
  const lab = newLab(null)
  synced(lab.addUser('x')!)
  const y = lab.addUser('y')!
  synced(y)
  synced(y)
  expect(asked(y)).toHaveLength(1)
})

test('a createChat that failed is tried again at the next synced, or after 10 s', async () => {
  const lab = newLab()
  synced(lab.addUser('ana')!)
  const bob = lab.addUser('bob')!
  synced(bob)
  socketOf(bob).says({ type: 'createChat', status: 'FAILURE', reason: 'the demo is full, try again later' })
  await settle()
  synced(bob)
  expect(asked(bob)).toHaveLength(2)
  socketOf(bob).says({ type: 'createChat', status: 'FAILURE', reason: 'the demo is full, try again later' })
  await vi.advanceTimersByTimeAsync(10_000)
  expect(asked(bob)).toHaveLength(3)
})

test('a chat the server deleted is created again, once', async () => {
  const { ana, bob, chatId } = await anaAndBob()
  ana.send(chatId, 'hi')
  ana.send(chatId, 'you?')
  const no = { type: 'sendMessage', status: 'FAILURE', reason: 'chat not found' }
  socketOf(ana).says(no, no)
  expect(asked(ana)).toEqual([id(bob)])
  const fresh = await created(ana, bob)
  expect(ana.state.chats.map((c) => c.id)).toEqual([fresh])
  expect(bob.state.chats.map((c) => c.id)).toEqual([fresh])
})

test('one bot only; it chats with everybody, also with who comes later', async () => {
  const lab = newLab()
  const ana = lab.addUser('ana')!
  synced(ana)
  const bot = lab.addBot()
  expect(lab.addBot()).toBe(bot)
  expect(id(bot)).toMatch(/^robo#\d{6}$/)
  synced(bot)
  expect(asked(bot)).toEqual([id(ana)])
  await created(bot, ana)
  const bob = lab.addUser('bob')!
  synced(bob)
  expect(asked(bob)).toEqual([id(ana)])
  expect(asked(bot)).toEqual([id(ana), id(bob)])
})

test('the bot answers, also after a refresh, and stops when everybody leaves', async () => {
  const first = newLab()
  synced(first.addUser('ana')!)
  synced(first.addBot())
  const lab = newLab()
  const ana = lab.users[0]
  const bot = lab.bot!
  const socket = socketOf(bot)
  const said = () => socket.sentOf('sendMessage')
  const hi = (messageId: number) => ({ type: 'newMessage', chatId: 1, messageId, senderId: id(ana), body: 'hi', createdAt: '' })
  socketOf(bot).says({ type: 'chatUpdate', chatId: 1, name: '', participants: [id(ana), id(bot)] })
  synced(bot)
  socketOf(bot).says(hi(1))
  await vi.advanceTimersByTimeAsync(1000)
  expect(said()).toHaveLength(1)
  socketOf(bot).says(hi(2))
  lab.leave()
  await vi.advanceTimersByTimeAsync(60_000)
  expect(said()).toHaveLength(1)
})

test('the chat that opens first is with a person, and with the bot only if there is nobody else', () => {
  const lab = newLab()
  const ana = lab.addUser('ana')!
  const bot = id(lab.addBot())
  expect(firstToOpen(ana, bot)).toBeUndefined()
  socketOf(ana).says({ type: 'chatUpdate', chatId: 1, name: '', participants: [bot, id(ana)] })
  expect(firstToOpen(ana, bot)).toBe(bot)
  socketOf(ana).says({ type: 'chatUpdate', chatId: 2, name: '', participants: ['bob#2', id(ana)] })
  expect(firstToOpen(ana, bot)).toBe('bob#2')
})

test('waitingFor counts what an offline user has not got yet', async () => {
  const { lab, ana, bob, chatId } = await anaAndBob()
  const waiting = () => waitingFor(bob, lab.users.filter((u) => u !== bob))
  bob.goOffline()
  ana.send(chatId, 'one')
  expect(waiting()).toBe(0)                                    // not stored yet
  ana.send(chatId, 'two')
  socketOf(ana).says(
    { type: 'sendMessage', status: 'SUCCESS', messageId: 1 }, { type: 'sendMessage', status: 'SUCCESS', messageId: 2 })
  expect(waiting()).toBe(2)
  expect(waitingFor(ana, [bob])).toBe(0)
  bob.goOnline()
  for (const m of [1, 2]) {
    socketOf(bob).says({ type: 'newMessage', chatId, messageId: m, senderId: id(ana), body: 'x', createdAt: '' })
  }
  synced(bob)
  expect(waiting()).toBe(0)
  bob.goOffline()
  expect(waiting()).toBe(0)
})

test('a refresh brings back the users and the bot', () => {
  const lab = newLab()
  const names = [id(lab.addUser('ana')!), id(lab.addUser('bob')!)]
  const bot = id(lab.addBot())
  const again = newLab()
  expect(again.users.map(id)).toEqual(names)
  expect(again.users.every((u) => u.state.status === 'connecting')).toBe(true)
  expect(id(again.bot!)).toBe(bot)
})

test('leave forgets everybody', () => {
  const lab = newLab()
  const ana = lab.addUser('ana')!
  lab.addBot()
  lab.leave()
  expect(lab.users).toEqual([])
  expect(lab.bot).toBeNull()
  expect(ana.state.status).toBe('offline')
  expect(newLab().users).toEqual([])
})

test('users saved with an old 4-digit number are dropped', () => {
  saved.set('whatsapp-lab', JSON.stringify({ users: ['ana#4821'], bot: null }))
  expect(newLab().users).toEqual([])
})

test('nonsense or no storage: start fresh', () => {
  const broken = { getItem: () => { throw new Error('blocked') }, setItem: () => { throw new Error('blocked') }, removeItem: () => { throw new Error('blocked') } }
  for (const text of ['{', 'null', '[]', '{"users":5}', '{"users":[1,"noNumber",{}],"bot":7}']) {
    saved.set('whatsapp-lab', text)
    const lab = newLab()
    expect(lab.users).toEqual([])
    expect(lab.bot).toBeNull()
  }
  for (const s of [null, broken as unknown as Storage]) {
    const lab = newLab(s)
    expect(lab.addUser('ana')).not.toBeNull()
    lab.leave()
  }
})

test('listeners hear about new users and about every change of a user', () => {
  const lab = newLab()
  const listener = vi.fn()
  lab.subscribe(listener)
  const before = lab.version
  const ana = lab.addUser('ana')!
  expect(lab.version).toBeGreaterThan(before)
  listener.mockClear()
  synced(ana)
  expect(listener).toHaveBeenCalled()
})
