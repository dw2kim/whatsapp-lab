/** For tests: a WebSocket without a server. The test plays the server. */
export class FakeSocket {
  static all: FakeSocket[] = []
  static get last() {
    return FakeSocket.all[FakeSocket.all.length - 1]
  }
  static open = (url: string) => new FakeSocket(url) as unknown as WebSocket

  sent: any[] = []
  closed = false
  onmessage: ((e: { data: string }) => void) | null = null
  onclose: ((e: { code: number; reason: string }) => void) | null = null

  constructor(readonly url: string) {
    FakeSocket.all.push(this)
  }
  send(text: string) {
    this.sent.push(JSON.parse(text))
  }
  close() {
    this.closed = true
  }

  /** The server says something. */
  says(...commands: object[]) {
    for (const c of commands) this.onmessage?.({ data: JSON.stringify(c) })
  }
  /** The server or the network ends the connection. */
  drops(code = 1006, reason = '') {
    this.closed = true
    this.onclose?.({ code, reason })
  }
  sentOf(type: string) {
    return this.sent.filter((c) => c.type === type)
  }
}
