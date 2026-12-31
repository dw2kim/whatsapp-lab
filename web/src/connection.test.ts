import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { Connection, type Message } from './connection'
import { FakeSocket } from './fakeSocket'

const seconds = (n: number) => vi.advanceTimersByTime(n * 1000)
const incoming = (messageId: number, extra = {}) => ({
  type: 'newMessage', chatId: 1, messageId, senderId: 'bob#2', body: `m${messageId}`,
  createdAt: '2026-12-29T09:41:00Z', ...extra,
})

beforeEach(() => {
  vi.useFakeTimers()
  FakeSocket.all = []
})
afterEach(() => vi.useRealTimers())

function online(userSeq = 0) {
  const ana = new Connection('ana#1', 'ws://x/ws', FakeSocket.open)
  ana.goOnline()
  FakeSocket.last.says(
    { type: 'chatUpdate', chatId: 1, name: '', participants: ['ana#1', 'bob#2'] },
    { type: 'synced', userSeq },
  )
  return ana
}

test('the name is encoded in the address', () => {
  new Connection('\uBBFC a#1', 'ws://x/ws', FakeSocket.open).goOnline()
  expect(FakeSocket.last.url).toBe('ws://x/ws?userId=%EB%AF%BC%20a%231&clientId=web')
})

test('online only after synced', () => {
  const ana = new Connection('ana#1', 'ws://x/ws', FakeSocket.open)
  expect(ana.state.status).toBe('offline')
  ana.goOnline()
  expect(ana.state.status).toBe('connecting')
  const synced = vi.fn()
  ana.onSynced = synced
  FakeSocket.last.says({ type: 'synced', userSeq: 0 })
  expect(ana.state.status).toBe('online')
  expect(synced).toHaveBeenCalledOnce()
})

test('answers a ping', () => {
  online()
  FakeSocket.last.says({ type: 'ping', userSeq: 0 })
  expect(FakeSocket.last.sent).toEqual([{ type: 'pong' }])
})

test('the same message twice is shown once and acked twice', () => {
  const ana = online()
  const heard: Message[] = []
  ana.onMessage = (m) => heard.push(m)
  FakeSocket.last.says(incoming(7), incoming(7))
  expect(ana.state.messages.map((m) => m.body)).toEqual(['m7'])
  expect(heard).toHaveLength(1)
  expect(FakeSocket.last.sentOf('ack').map((a) => a.messageId)).toEqual([7, 7])
})

test('a message from a chat we have not heard of opens that chat', () => {
  const ana = online()
  FakeSocket.last.says(incoming(7, { chatId: 5, senderId: 'carol#3' }))
  expect(ana.state.chats).toContainEqual({ id: 5, participants: ['ana#1', 'carol#3'] })
})

test('two messages get their ids in order, and our own echo is not shown again', () => {
  const ana = online()
  const heard = vi.fn()
  ana.onMessage = heard
  ana.send(1, 'one')
  ana.send(1, 'two')
  expect(ana.state.messages.map((m) => m.state)).toEqual(['sending', 'sending'])
  FakeSocket.last.says(
    { type: 'sendMessage', status: 'SUCCESS', messageId: 10 },
    incoming(10, { senderId: 'ana#1', body: 'one', userSeq: 1 }),
    { type: 'sendMessage', status: 'SUCCESS', messageId: 11 },
  )
  expect(ana.state.messages.map((m) => [m.body, m.id, m.state])).toEqual([['one', 10, 'stored'], ['two', 11, 'stored']])
  expect(heard).not.toHaveBeenCalled()
})

test('a FAILURE marks only that message, with the reason', () => {
  const ana = online()
  ana.send(1, 'one')
  ana.send(1, 'two')
  FakeSocket.last.says(
    { type: 'sendMessage', status: 'FAILURE', reason: 'too fast, wait a minute' },
    { type: 'sendMessage', status: 'SUCCESS', messageId: 11 },
  )
  expect(ana.state.messages.map((m) => [m.state, m.reason])).toEqual([
    ['failed', 'too fast, wait a minute'], ['stored', undefined]])
})

test('a lost connection fails the waiting message, and retry sends it again', () => {
  const ana = online()
  ana.send(1, 'one')
  FakeSocket.last.drops()
  expect(ana.state.messages[0].state).toBe('failed')
  seconds(1)
  FakeSocket.last.says({ type: 'synced', userSeq: 0 })
  ana.retry(ana.state.messages[0].key)
  expect(FakeSocket.last.sentOf('sendMessage')).toEqual([{ type: 'sendMessage', chatId: 1, body: 'one' }])
  FakeSocket.last.says({ type: 'sendMessage', status: 'SUCCESS', messageId: 12 })
  expect(ana.state.messages.map((m) => m.state)).toEqual(['stored'])
})

test('nobody ever sees "online" without a connection', () => {
  const ana = online()
  ana.send(1, 'one')
  const seen: string[] = []
  ana.subscribe(() => seen.push(ana.state.status))
  ana.goOffline()
  expect(seen).not.toContain('online')
})

test('sending while not connected fails at once', () => {
  const ana = online()
  ana.goOffline()
  ana.send(1, 'one')
  expect(ana.state.messages[0].state).toBe('failed')
})

test('createChat gives the id, and its chatUpdate changes nothing', async () => {
  const ana = online()
  const created = ana.createChat('carol#3')
  expect(FakeSocket.last.sentOf('createChat')).toEqual([{ type: 'createChat', name: '', participants: ['carol#3'] }])
  FakeSocket.last.says(
    { type: 'createChat', status: 'SUCCESS', chatId: 2 },
    { type: 'chatUpdate', chatId: 2, name: '', participants: ['ana#1', 'carol#3'] },
  )
  expect(await created).toBe(2)
  expect(ana.state.chats.map((c) => c.id)).toEqual([1, 2])
})

test('createChat rejects on FAILURE and on a lost connection', async () => {
  const ana = online()
  const refused = ana.createChat('carol#3')
  FakeSocket.last.says({ type: 'createChat', status: 'FAILURE', reason: 'name too long' })
  await expect(refused).rejects.toThrow('name too long')
  const lost = ana.createChat('carol#3')
  FakeSocket.last.drops()
  await expect(lost).rejects.toThrow()
})

test('one chat per pair: a newer one takes over the messages', () => {
  const ana = online()
  ana.send(1, 'one')
  const gone = vi.fn()
  ana.onChatGone = gone
  FakeSocket.last.says({ type: 'sendMessage', status: 'FAILURE', reason: 'chat not found' })
  expect(gone).toHaveBeenCalledWith('bob#2')
  FakeSocket.last.says({ type: 'chatUpdate', chatId: 9, name: '', participants: ['bob#2', 'ana#1'] })
  expect(ana.state.chats.map((c) => c.id)).toEqual([9])
  ana.retry(ana.state.messages[0].key)
  expect(FakeSocket.last.sentOf('sendMessage')[1].chatId).toBe(9)
  // An older one, or a message for it, does not bring the old chat back.
  FakeSocket.last.says({ type: 'chatUpdate', chatId: 1, name: '', participants: ['ana#1', 'bob#2'] }, incoming(20))
  expect(ana.state.chats.map((c) => c.id)).toEqual([9])
  expect(ana.state.messages.map((m) => m.chatId)).toEqual([9, 9])
})

test('a message for an older chat of the pair, which we never heard of, is shown in the newer one', () => {
  const ana = new Connection('ana#1', 'ws://x/ws', FakeSocket.open)
  ana.goOnline()
  FakeSocket.last.says({ type: 'chatUpdate', chatId: 2, name: '', participants: ['ana#1', 'bob#2'] }, incoming(7))
  expect(ana.state.chats.map((c) => c.id)).toEqual([2])
  expect(ana.state.messages.map((m) => m.chatId)).toEqual([2])
})

test('a ping ahead of us sends one sync, not two', () => {
  online(3)
  const socket = FakeSocket.last
  socket.says(incoming(1, { userSeq: 4 }), { type: 'ping', userSeq: 4 })
  expect(socket.sentOf('sync')).toHaveLength(0)
  socket.says({ type: 'ping', userSeq: 5 }, { type: 'ping', userSeq: 6 })
  expect(socket.sentOf('sync')).toHaveLength(1)
  socket.says({ type: 'synced', userSeq: 6 }, { type: 'ping', userSeq: 6 })
  expect(socket.sentOf('sync')).toHaveLength(1)
  socket.says({ type: 'ping', userSeq: 7 })
  expect(socket.sentOf('sync')).toHaveLength(2)
})

test('a counter that started again sends a sync', () => {
  online(3)
  FakeSocket.last.says(incoming(1, { userSeq: 1 }))
  expect(FakeSocket.last.sentOf('sync')).toHaveLength(1)
})

test('without a number (Redis down) there is nothing to compare', () => {
  const ana = new Connection('ana#1', 'ws://x/ws', FakeSocket.open)
  ana.goOnline()
  FakeSocket.last.says({ type: 'synced' }, { type: 'ping' }, incoming(1), { type: 'ping' })
  expect(FakeSocket.last.sentOf('sync')).toHaveLength(0)
})

test('reconnects after 1, 2, 4, 8, 10, 10 s, and after synced from 1 again', () => {
  online()
  for (const wait of [1, 2, 4, 8, 10, 10]) {
    const before = FakeSocket.all.length
    FakeSocket.last.drops()
    seconds(wait - 0.1)
    expect(FakeSocket.all).toHaveLength(before)
    seconds(0.1)
    expect(FakeSocket.all).toHaveLength(before + 1)
  }
  FakeSocket.last.says({ type: 'synced', userSeq: 0 })
  const before = FakeSocket.all.length
  FakeSocket.last.drops()
  seconds(1)
  expect(FakeSocket.all).toHaveLength(before + 1)
})

test('25 s of silence reconnects, a ping in time does not', () => {
  const ana = online()
  const socket = FakeSocket.last
  seconds(20)
  socket.says({ type: 'ping', userSeq: 0 })
  seconds(24)
  expect(socket.closed).toBe(false)
  seconds(1)
  expect(socket.closed).toBe(true)
  expect(ana.state.status).toBe('connecting')
  seconds(1)
  expect(FakeSocket.all).toHaveLength(2)
})

test('an old socket is not listened to any more', () => {
  const ana = online()
  const old = FakeSocket.last
  ana.goOffline()
  old.says(incoming(1))
  old.drops()
  seconds(60)
  expect(ana.state.messages).toEqual([])
  expect(ana.state.status).toBe('offline')
  expect(FakeSocket.all).toHaveLength(1)
})

test('wake reconnects at once, and does nothing when online or offline by choice', () => {
  const ana = online()
  ana.wake()
  expect(FakeSocket.all).toHaveLength(1)
  FakeSocket.last.drops()
  ana.wake()
  expect(FakeSocket.all).toHaveLength(2)
  ana.wake()
  expect(FakeSocket.all).toHaveLength(2)                       // already trying
  ana.goOffline()
  ana.wake()
  expect(FakeSocket.all).toHaveLength(2)
})

test('wake after a long sleep does not trust the old connection', () => {
  const ana = online()
  vi.setSystemTime(Date.now() + 3_600_000)                     // the clock went on, the timers did not
  ana.wake()
  expect(FakeSocket.all).toHaveLength(2)
  expect(FakeSocket.all[0].closed).toBe(true)
})

test('1008 is a refusal: no more tries until goOnline', () => {
  const ana = online()
  FakeSocket.last.drops(1008, 'the demo is full, try again later')
  expect(ana.state).toMatchObject({ status: 'refused', reason: 'the demo is full, try again later' })
  seconds(60)
  ana.wake()
  expect(FakeSocket.all).toHaveLength(1)
  ana.goOnline()
  expect(FakeSocket.all).toHaveLength(2)
  expect(ana.state).toMatchObject({ status: 'connecting', reason: undefined })
})

test('last seen: asked, answered, and forgotten when we are offline', () => {
  const ana = online()
  ana.askLastSeen('bob#2')
  expect(FakeSocket.last.sent).toEqual([{ type: 'getLastSeen', targetUserId: 'bob#2' }])
  FakeSocket.last.says({ type: 'getLastSeen', status: 'SUCCESS', targetUserId: 'bob#2', lastSeen: 'ONLINE' })
  expect(ana.state.lastSeen).toEqual({ 'bob#2': 'ONLINE' })
  ana.goOffline()
  expect(ana.state.lastSeen).toEqual({})
  ana.askLastSeen('bob#2')                                     // nobody to ask: no error
})

test('every change is a new state object, and listeners hear about it', () => {
  const ana = online()
  const before = ana.state
  const listener = vi.fn()
  const stop = ana.subscribe(listener)
  FakeSocket.last.says(incoming(1))
  expect(ana.state).not.toBe(before)
  expect(listener).toHaveBeenCalled()
  stop()
  listener.mockClear()
  FakeSocket.last.says(incoming(2))
  expect(listener).not.toHaveBeenCalled()
})
