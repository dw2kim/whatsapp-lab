import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { reply, runBot } from './bot'
import { Connection } from './connection'
import { FakeSocket } from './fakeSocket'

const seconds = (n: number) => vi.advanceTimersByTime(n * 1000)
const synced = { type: 'synced', userSeq: 0 }
const chat = (chatId: number, who: string) => ({ type: 'chatUpdate', chatId, name: '', participants: ['robo#1', who] })
let nextId = 100
const from = (senderId: string, body: string, chatId = 1) =>
  ({ type: 'newMessage', chatId, messageId: nextId++, senderId, body, createdAt: '' })
const said = (s = FakeSocket.last) => s.sentOf('sendMessage').map((m) => [m.chatId, m.body])

let bot: Connection
let stop: () => void

beforeEach(() => {
  vi.useFakeTimers()
  FakeSocket.all = []
  bot = new Connection('robo#1', 'ws://x/ws', FakeSocket.open)
  stop = runBot(bot)
  bot.goOnline()
})
afterEach(() => vi.useRealTimers())

test('reply: greeting, question, and three lines in turn', () => {
  for (const hi of ['hi', 'Hello!', 'HEY you']) expect(reply(hi, 0)).toMatch(/^Hi/)
  expect(reply('this is it', 0)).not.toMatch(/^Hi/)
  expect(reply('who are you?', 0)).toBe('I am a very small bot. Ask me something easier!')
  expect([0, 1, 2, 3].map((turn) => reply('ok', turn))).toEqual([
    'Beep boop. Message received!',
    'Try "go offline" on your phone, then write to yourself from another user.',
    'I only know a few lines, but I never lose a message.',
    'Beep boop. Message received!',
  ])
})

test('says hello once in a new chat', () => {
  FakeSocket.last.says(synced, chat(1, 'ana#1'), chat(1, 'ana#1'))
  expect(said()).toHaveLength(1)
  expect(said()[0][1]).toContain('ana')
  FakeSocket.last.says(chat(2, 'bob#2'))
  expect(said()).toHaveLength(2)
})

test('no second hello after a refresh or in the chat that replaces a deleted one', () => {
  FakeSocket.last.says(chat(1, 'ana#1'), synced)               // it had this chat before
  expect(said()).toEqual([])
  FakeSocket.last.says(chat(2, 'ana#1'))
  expect(said()).toEqual([])
})

test('answers after 1 s, and never itself', () => {
  FakeSocket.last.says(chat(1, 'ana#1'), synced, from('ana#1', 'ok'), from('robo#1', 'ok'))
  expect(said()).toEqual([])
  seconds(1)
  expect(said()).toEqual([[1, 'Beep boop. Message received!']])
  seconds(5)
  expect(said()).toHaveLength(1)
})

/** Four answers, "brb", gone. */
function untilBrb() {
  FakeSocket.last.says(chat(1, 'ana#1'), chat(2, 'bob#2'), synced)
  for (let i = 0; i < 4; i++) {
    FakeSocket.last.says(from('ana#1', 'ok'))
    seconds(1)
  }
}

test('after the 4th answer it leaves for 10 s and then says what was waiting', () => {
  untilBrb()
  expect(said()).toHaveLength(5)
  expect(said()[4]).toEqual([1, 'brb, my battery is low'])
  seconds(1)                                                   // time for "brb" to be stored
  expect(bot.state.status).toBe('offline')
  seconds(9.9)
  expect(bot.state.status).toBe('offline')
  seconds(0.1)
  expect(bot.state.status).toBe('connecting')
  FakeSocket.last.says(from('ana#1', 'a'), from('ana#1', 'b?'), from('bob#2', 'c', 2), synced)
  expect(said()).toEqual([
    [1, 'back! 2 messages were waiting in my inbox.'], [2, 'back! 1 message was waiting in my inbox.']])
  seconds(5)
  expect(said()).toHaveLength(2)                               // they got their answer
  FakeSocket.last.says(from('ana#1', 'ok'))
  seconds(1)
  expect(said()).toHaveLength(3)                               // and it talks again
})

test('a message that came just before it left is answered when it is back', () => {
  untilBrb()
  FakeSocket.last.says(from('ana#1', 'who?'))
  seconds(11)
  FakeSocket.last.says(synced)
  seconds(1)
  expect(said()).toEqual([[1, 'I am a very small bot. Ask me something easier!']])
})

test('it leaves only once, also when more questions wait', () => {
  FakeSocket.last.says(chat(1, 'ana#1'), synced, ...Array.from({ length: 7 }, () => from('ana#1', 'ok')))
  seconds(5)
  expect(said()).toHaveLength(5)                               // 4 answers and "brb"
  expect(bot.state.status).toBe('offline')
  seconds(10)
  expect(bot.state.status).toBe('connecting')
  FakeSocket.last.says(synced)
  seconds(4)
  expect(said()).toHaveLength(3)                               // the other 3
})

test('an ordinary lost connection is not a break', () => {
  FakeSocket.last.says(chat(1, 'ana#1'), synced)
  FakeSocket.last.drops()
  seconds(1)
  FakeSocket.last.says(from('ana#1', 'ok'), synced)
  seconds(1)
  expect(said()).toEqual([[1, 'Beep boop. Message received!']])
})

test('stop cancels a waiting answer and the return', () => {
  FakeSocket.last.says(chat(1, 'ana#1'), synced, from('ana#1', 'ok'))
  stop()
  seconds(5)
  expect(said()).toEqual([])
  stop = runBot(bot)
  untilBrb()
  seconds(1)
  stop()
  seconds(60)
  expect(bot.state.status).toBe('offline')
})
