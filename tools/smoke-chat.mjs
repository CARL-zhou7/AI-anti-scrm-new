import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { once } from 'node:events'
import WebSocket from '../frontend/node_modules/ws/wrapper.mjs'
import { runAnalysisSmoke } from './smoke-chat-analysis.mjs'
import { runRtcSmoke } from './smoke-chat-rtc.mjs'
import { runRecordingSmoke } from './smoke-chat-recording.mjs'

const origin = new URL(process.argv[2] || 'http://127.0.0.1:8100')
if (origin.protocol !== 'http:' || !['localhost', '127.0.0.1', '[::1]'].includes(origin.hostname)) {
  throw new Error('Use an isolated loopback test instance with an empty or disposable MySQL database.')
}
const api = new URL('/anti.scam/v1/', origin)
const suffix = randomUUID().slice(0, 8)
const password = randomUUID().slice(0, 24)
const clients = new Set()

class BrowserSession {
  cookies = new Map()

  async request(method, path, expected = 200, { body, token, role, range } = {}) {
    const headers = { Cookie: [...this.cookies].map(([k, v]) => k + '=' + v).join('; ') }
    if (token) headers['X-CSRF-TOKEN'] = token
    if (role) headers['X-Login-Role'] = role
    if (range) headers.Range = range
    const form = body instanceof FormData
    if (body && !form) headers['Content-Type'] = 'application/json'
    const response = await fetch(new URL(path, api), {
      method, headers, body: form ? body : body && JSON.stringify(body), signal: AbortSignal.timeout(12_000),
    })
    for (const cookie of response.headers.getSetCookie()) {
      const [key, value] = cookie.split(';', 1)[0].split('=', 2)
      if (value) this.cookies.set(key, value)
      else this.cookies.delete(key)
    }
    const result = response.headers.get('content-type')?.startsWith('audio/')
      ? Buffer.from(await response.arrayBuffer()) : await response.json()
    assert.equal(response.status, expected, method + ' ' + path + ' ' + (result.code || ''))
    assert.match(response.headers.get('Cache-Control') || '', /no-store/, path)
    if (Buffer.isBuffer(result)) return result
    return response.ok ? result.data : result
  }

  async csrf(role) { return (await this.request('GET', 'auth/csrf', 200, { role })).token }

  async register(username) {
    const token = await this.csrf()
    await this.request('POST', 'auth/register', 201, { token, body: { username, password, confirmPassword: password } })
    this.account = await this.login(username, password)
  }

  async login(username, secret, role) {
    return this.request('POST', 'auth/login', 200, { token: await this.csrf(role), role, body: { username, password: secret } })
  }

  async confirm() {
    const policy = await this.request('GET', 'chat/consent')
    assert.equal(policy.requiresReview, true)
    this.token = await this.csrf()
    const body = { recording: false, transcription: false, analysis: false, expectedVersion: policy.version,
      policyVersion: policy.policyVersion, requestKey: randomUUID() }
    const updated = await this.request('PUT', 'chat/consent', 200, { token: this.token, body })
    assert.equal(updated.version, '1')
    assert.deepEqual(await this.request('PUT', 'chat/consent', 200, { token: this.token, body }), updated)
    assert.equal((await this.request('PUT', 'chat/consent', 409, {
      token: this.token, body: { ...body, requestKey: randomUUID() },
    })).code, 'VERSION_CONFLICT')
  }

  write(method, path, body, expected = 200) { return this.request(method, path, expected, { token: this.token, body }) }

  open(site = origin.origin) {
    const socket = new WebSocket(new URL('ws://' + origin.host + api.pathname + 'chat/ws'), {
      origin: site, headers: { Cookie: [...this.cookies].map(([k, v]) => k + '=' + v).join('; ') },
      handshakeTimeout: 5000,
    })
    clients.add(socket)
    socket.on('error', () => {})
    const buffered = []
    socket.on('message', data => buffered.push(JSON.parse(data.toString())))
    return {
      socket,
      send: message => socket.send(JSON.stringify(message)),
      async take(type, where = () => true) {
        const end = Date.now() + 5000
        while (Date.now() < end) {
          const index = buffered.findIndex(frame => frame.type === type && where(frame))
          if (index >= 0) return buffered.splice(index, 1)[0]
          await new Promise(resolve => setTimeout(resolve, 30))
        }
        throw new Error('Missing WS frame: ' + type + '; buffered types: ' + buffered.map(item => item.type).join(','))
      },
    }
  }

  async connect() {
    const connection = this.open()
    await once(connection.socket, 'open', { signal: AbortSignal.timeout(5000) })
    connection.send({ type: 'session.bind', csrfToken: this.token })
    await connection.take('session.ready')
    return connection
  }
}

const a = new BrowserSession()
const b = new BrowserSession()
const unrelated = new BrowserSession()
const form = (data, key, type = 'audio/webm') => {
  const result = new FormData()
  result.set('audio', new Blob([data], { type }), type === 'audio/mp4' ? 'sample.mp4' : 'sample.webm')
  result.set('requestKey', key)
  return result
}
function audioFixture(executable, length, mp4 = false) {
  const args = mp4 ? ['-c:a', 'aac', '-movflags', 'frag_keyframe+empty_moov', '-f', 'mp4']
    : ['-c:a', 'libopus', '-f', 'webm']
  const result = spawnSync(executable, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i',
    'sine=frequency=440:sample_rate=48000', '-t', String(length), ...args, 'pipe:1'])
  assert.equal(result.status, 0, result.error?.message || result.stderr?.toString())
  return result.stdout
}

try {
  await new BrowserSession().request('GET', 'chat/consent', 401)
  await Promise.all([a.register('ChatA_' + suffix), b.register('ChatB_' + suffix), unrelated.register('ChatC_' + suffix)])
  await Promise.all([a.confirm(), b.confirm(), unrelated.confirm()])
  const target = 'chat/users?username=' + b.account.username.toLowerCase()
  assert.equal((await a.request('GET', target)).matches[0].user.userId, b.account.id)
  assert.deepEqual((await b.request('GET', target)).matches, [])

  const badOrigin = a.open('http://outside.invalid')
  await once(badOrigin.socket, 'unexpected-response', { signal: AbortSignal.timeout(5000) }).then(([, response]) => {
    assert.equal(response.statusCode, 403)
    response.resume()
    badOrigin.socket.terminate()
  })
  const missingBind = a.open()
  await once(missingBind.socket, 'open', { signal: AbortSignal.timeout(5000) })
  missingBind.send({ type: 'ping', nonce: 'unbound' })
  assert.equal((await missingBind.take('error')).code, 'CSRF_INVALID')
  let socketA = await a.connect()
  const socketB = await b.connect()
  const aBody = { userId: b.account.id, requestKey: randomUUID() }
  const [first, crossed] = await Promise.all([
    a.write('POST', 'chat/friend-requests', aBody),
    b.write('POST', 'chat/friend-requests', { userId: a.account.id, requestKey: randomUUID() }),
  ])
  assert.equal(first.inviteId, crossed.inviteId)
  assert.equal(first.status, 'PENDING')
  assert.equal((await a.request('GET', 'chat/friends')).items.length, 0)
  const recipient = first.recipient.userId === a.account.id ? a : b
  const applicant = recipient === a ? b : a
  const recipientSocket = recipient === a ? socketA : socketB
  const applicantSocket = recipient === a ? socketB : socketA
  assert.equal((await recipientSocket.take('contact.changed', item => item.inviteId === first.inviteId)).inviteStatus, 'PENDING')
  assert.equal((await applicantSocket.take('contact.changed')).inviteId, undefined)
  const decide = 'chat/friend-requests/' + first.inviteId + '/decision'
  await applicant.write('POST', decide, { action: 'ACCEPT', requestKey: randomUUID() }, 404)
  await recipient.write('POST', decide, { action: 'REJECT', requestKey: randomUUID() })
  assert.equal((await applicantSocket.take('contact.changed', item => item.inviteId === first.inviteId)).inviteStatus, 'REJECTED')
  const fresh = await a.write('POST', 'chat/friend-requests', { ...aBody, requestKey: randomUUID() })
  assert.notEqual(fresh.inviteId, first.inviteId)
  const accepted = await b.write('POST', 'chat/friend-requests/' + fresh.inviteId + '/decision',
    { action: 'ACCEPT', requestKey: randomUUID() })
  assert.equal((await socketA.take('contact.changed', item => item.inviteId === fresh.inviteId)).inviteStatus, 'ACCEPTED')
  const dialogId = accepted.dialogId
  assert.equal((await a.request('GET', 'chat/dialogs')).items[0].dialogId, dialogId)
  const dialogPath = 'chat/dialogs/' + dialogId
  await unrelated.request('GET', dialogPath + '/messages', 404)

  const firstFrame = { type: 'message.send', dialogId, requestKey: randomUUID(), text: '你好，测试 👋' }
  socketA.send(firstFrame)
  const incoming = await socketB.take('message.created')
  assert.equal(incoming.message.text, firstFrame.text)
  const firstId = incoming.message.messageId
  assert.equal(incoming.message.seq, '1')
  assert.equal(incoming.requestKey, undefined)
  const firstAck = await socketA.take('message.ack')
  socketA.socket.close()
  socketA = await a.connect()
  socketA.send(firstFrame)
  assert.deepEqual(await socketA.take('message.ack'), firstAck)
  socketA.send({ ...firstFrame, text: 'same key, different body' })
  assert.equal((await socketA.take('error', item => item.requestKey === firstFrame.requestKey)).code, 'IDEMPOTENCY_CONFLICT')

  const secondFrame = { ...firstFrame, requestKey: randomUUID(), text: '第二条' }
  socketA.send(secondFrame)
  const secondAck = await socketA.take('message.ack')
  assert.equal(secondAck.seq, '2')
  await socketB.take('message.created')
  await unrelated.request('GET', 'chat/messages/' + firstId, 404)
  await b.write('DELETE', 'chat/messages/' + firstId)
  await b.request('GET', 'chat/messages/' + firstId, 404)
  assert.equal((await a.request('GET', 'chat/messages/' + firstId)).text, firstFrame.text)
  const hole = await b.request('GET', dialogPath + '/messages?limit=1&afterSeq=0')
  assert.deepEqual(hole.items, [])
  assert.equal(hole.scannedThrough, '1')
  assert.equal(hole.hasMore, true)
  const catchup = await b.request('GET', dialogPath + '/messages?afterSeq=1&throughSeq=' + hole.throughSeq)
  assert.deepEqual(catchup.items.map(item => item.seq), ['2'])
  const history = await a.request('GET', dialogPath + '/messages?limit=1')
  const cursor = encodeURIComponent(history.nextCursor)
  assert.equal((await a.request('GET', dialogPath + '/messages?cursor=' + cursor)).items[0].seq, '1')
  await b.request('GET', dialogPath + '/messages?cursor=' + cursor, 400)
  await a.write('PUT', dialogPath + '/read', { readSeq: '2' })
  assert.equal((await a.write('PUT', dialogPath + '/read', { readSeq: '1' })).readSeq, '2')
  await a.write('PUT', dialogPath + '/read', { readSeq: '9007199254740993' }, 400)

  const upload = dialogPath + '/voice-messages'
  await unrelated.write('POST', upload, form(Buffer.from('spoof'), randomUUID()), 404)
  assert.equal((await a.write('POST', upload, form(Buffer.from('spoof'), randomUUID()), 400)).code, 'INVALID_AUDIO')
  await a.write('POST', upload, form(Buffer.alloc(5 * 1024 * 1024 + 1), randomUUID()), 413)
  const ffmpeg = process.env.CHAT_SMOKE_FFMPEG
  if (ffmpeg) {
    const secondSession = new BrowserSession()
    secondSession.cookies = new Map(b.cookies)
    for (const type of ['audio/webm', 'audio/mp4']) {
      const fixture = audioFixture(ffmpeg, 1, type === 'audio/mp4')
      const key = randomUUID()
      const voice = await a.write('POST', upload, form(fixture, key, type))
      assert.equal(voice.kind, 'VOICE')
      assert.ok(voice.durationMs > 900 && voice.durationMs < 1200)
      assert.equal(voice.voicePlayed, undefined)
      assert.deepEqual(await a.write('POST', upload, form(fixture, key, type)), voice)
      const messagePath = 'chat/messages/' + voice.messageId
      const audio = messagePath + '/audio'
      const played = messagePath + '/played'
      assert.equal((await socketB.take('message.created', item => item.message.messageId === voice.messageId)).message.voicePlayed,
        false)
      assert.equal((await b.request('GET', audio)).subarray(0, 4).toString(), 'RIFF')
      assert.equal((await b.request('GET', audio, 206, { range: 'bytes=0-3' })).toString(), 'RIFF')
      await unrelated.request('GET', audio, 404)
      assert.equal((await b.request('GET', messagePath)).voicePlayed, false)
      await a.write('PUT', played, undefined, 404)
      await unrelated.write('PUT', played, undefined, 404)
      await b.write('PUT', 'chat/messages/' + secondAck.messageId + '/played', undefined, 404)
      assert.deepEqual(await Promise.all([b.write('PUT', played), b.write('PUT', played)]), [{ done: true }, { done: true }])
      assert.deepEqual(await socketB.take('voice.played'), { type: 'voice.played', messageId: voice.messageId, dialogId })
      assert.equal((await secondSession.request('GET', messagePath)).voicePlayed, true)
      const history = await secondSession.request('GET', dialogPath + '/messages')
      assert.equal(history.items.find(item => item.messageId === voice.messageId).voicePlayed, true)
      const delta = await secondSession.request('GET', dialogPath + '/messages?afterSeq=2')
      assert.equal(delta.items.find(item => item.messageId === voice.messageId).voicePlayed, true)
      assert.equal((await a.request('GET', messagePath)).voicePlayed, undefined)
      await b.write('DELETE', messagePath)
      await b.write('PUT', played, undefined, 404)
      await b.request('GET', audio, 404)
      assert.ok((await a.request('GET', audio)).length > 44)
    }
    const long = audioFixture(ffmpeg, 61)
    await a.write('POST', upload, form(long, randomUUID()), 400)
    console.log('Voice: WebM and MP4 decode, playback ranges, private played state, idempotency and upload limits passed.')
  }

  const friend = (await a.request('GET', 'chat/friends')).items[0]
  const remove = 'chat/friends/' + b.account.id + '?dialogId=' + dialogId + '&requestNo=' + friend.requestNo
  await a.write('DELETE', remove)
  socketA.send({ ...firstFrame, requestKey: randomUUID() })
  assert.equal((await socketA.take('error', item => item.code === 'NOT_FRIENDS')).code, 'NOT_FRIENDS')
  assert.equal((await b.request('GET', dialogPath + '/messages')).items[0].text, secondFrame.text)

  const adminName = process.env.CHAT_SMOKE_ADMIN
  const adminPassword = process.env.CHAT_SMOKE_ADMIN_PASSWORD
  if (adminName && adminPassword) {
    const admin = await a.login(adminName, adminPassword, 'ADMIN')
    assert.equal(admin.role, 'ADMIN')
    a.token = await a.csrf()
    socketA = await a.connect()
  }
  const closed = once(socketA.socket, 'close', { signal: AbortSignal.timeout(8000) })
  await a.write('POST', 'auth/logout')
  await closed
  await a.request('GET', 'chat/consent', 401)
  if (adminName && adminPassword) assert.equal((await a.request('GET', 'auth/me', 200, { role: 'ADMIN' })).role, 'ADMIN')
  console.log('Chat: auth boundaries, friend decisions, live delivery, retries, recovery, private history and logout passed.')
  if (process.argv.includes('--analysis')) await runAnalysisSmoke({ BrowserSession, suffix, form, audioFixture })
  if (process.argv.includes('--rtc')) await runRtcSmoke({ BrowserSession, suffix })
  if (process.argv.includes('--recording')) await runRecordingSmoke({ BrowserSession, suffix, origin })
} finally {
  for (const connection of clients) connection.terminate()
}
