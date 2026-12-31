import { type Connection, type Message, otherIn } from './connection'

const ANSWER_MS = 1_000
const ANSWERS_BEFORE_BREAK = 4
const BREAK_MS = 10_000

const LINES = [
  'Beep boop. Message received!',
  'Try "go offline" on your phone, then write to yourself from another user.',
  'I only know a few lines, but I never lose a message.',
]

/** No AI: a few lines, the same for everybody. */
export function reply(text: string, turn: number): string {
  if (/^\s*(hi|hello|hey)\b/i.test(text)) return 'Hi! Nice to meet you. I am a bot.'
  if (text.includes('?')) return 'I am a very small bot. Ask me something easier!'
  return LINES[turn % LINES.length]
}

/**
 * Lets the bot talk. After its 4th answer it goes offline for 10 s, to show what the lab is about:
 * messages wait in its inbox. Returns "stop".
 */
export function runBot(bot: Connection): () => void {
  const others = () => bot.state.chats.map((c) => otherIn(c, bot.state.userId))
  const known = new Set(others())
  const questions: Message[] = []                          // to be answered, one per second
  const inInbox = new Map<number, number>()                // chat -> messages that came while it was away
  let away = false
  let answers = 0
  let turn = 0
  let timer: ReturnType<typeof setTimeout> | undefined

  function later(what: () => void, ms: number) {
    timer = setTimeout(() => {
      timer = undefined
      what()
    }, ms)
  }

  function answerLater() {
    if (!timer && !away && questions.length > 0) later(answer, ANSWER_MS)
  }

  function answer() {
    if (bot.state.status !== 'online') return              // changed() goes on when it is back
    const { chatId, body } = questions.shift()!
    const text = reply(body, turn++)
    if (++answers === ANSWERS_BEFORE_BREAK) {
      answers = 0
      later(leave, ANSWER_MS)                              // first let "brb" be stored
      bot.send(chatId, text)
      bot.send(chatId, 'brb, my battery is low')
    } else {
      bot.send(chatId, text)
      answerLater()
    }
  }

  function leave() {
    away = true
    bot.goOffline()
    later(() => bot.goOnline(), BREAK_MS)
  }

  function comeBack() {
    away = false
    for (const [chatId, n] of inInbox) {
      bot.send(chatId, `back! ${n === 1 ? '1 message was' : `${n} messages were`} waiting in my inbox.`)
    }
    inInbox.clear()
  }

  function changed() {
    const online = bot.state.status === 'online'
    for (const other of others()) {
      if (known.has(other)) continue
      known.add(other)
      // Chats it already had come before "online": no second hello after a refresh.
      if (online) hello(other)
    }
    if (online && away) comeBack()
    if (online) answerLater()
  }

  function hello(other: string) {
    const chat = bot.state.chats.find((c) => otherIn(c, bot.state.userId) === other)!
    bot.send(chat.id, `Hello ${other.split('#')[0]}! Write me something. Now and then I go offline: watch what happens.`)
  }

  bot.onMessage = (m) => {
    if (away) inInbox.set(m.chatId, (inInbox.get(m.chatId) ?? 0) + 1)
    else questions.push(m)
    answerLater()
  }
  const unsubscribe = bot.subscribe(changed)

  return () => {
    clearTimeout(timer)
    unsubscribe()
    bot.onMessage = undefined
  }
}
