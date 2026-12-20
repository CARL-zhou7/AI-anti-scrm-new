import assert from 'node:assert/strict'
import { createHash, createHmac } from 'node:crypto'
import { createServer } from 'node:http'

const { APP_CHAT_RTC_APP_ID: appId, APP_CHAT_RTC_APP_KEY: appKey,
  APP_CHAT_RTC_ACCESS_KEY: access, APP_CHAT_RTC_SECRET_KEY: secret } = process.env
assert.ok(appId?.length === 24 && appKey && access && secret, 'Supply fixture-only RTC settings.')
const sign = (key, value) => createHmac('sha256', key).update(value).digest()
const sha = value => createHash('sha256').update(value).digest('hex')
const rooms = new Map()
const bans = new Set()
const probes = new Map()
const tasks = new Map()
const objects = new Map()
const callbackKey = process.env.APP_CHAT_RECORDING_CALLBACK_KEY || 'fixture-callback-secret'

function recordingEvent(task, duration) {
  const data = task.TargetStreams.StreamList.map((stream, index) => {
    const key = `${task.TaskId}_${stream.UserId}_${task.StartTime}_${duration}_fixture.wav`
    const wav = Buffer.alloc(44 + duration * 32)
    wav.write('RIFF'); wav.writeUInt32LE(wav.length - 8, 4); wav.write('WAVEfmt ', 8)
    wav.writeUInt32LE(16, 16); wav.writeUInt16LE(1, 20); wav.writeUInt16LE(1, 22)
    wav.writeUInt32LE(16000, 24); wav.writeUInt32LE(32000, 28); wav.writeUInt16LE(2, 32); wav.writeUInt16LE(16, 34)
    wav.write('data', 36); wav.writeUInt32LE(wav.length - 44, 40)
    for (let offset = 44; offset < wav.length; offset += 2) wav.writeInt16LE(index === 0 ? 1000 : 2000, offset)
    objects.set(key, wav)
    return { Stream: stream, ObjectKey: key, Duration: duration, TimeStamp: Date.now(), SampleRate: 16000, BitsPerSample: 16, Channels: 1, Size: wav.length }
  })
  const event = { EventType: 'SegmentRealTimeData', EventData: JSON.stringify({ AppId: appId, RoomId: task.RoomId,
    TaskId: task.TaskId, Bucket: task.StorageConfig.TosConfig.Bucket, Data: data }), EventTime: new Date().toISOString(),
    EventId: `fixture-${task.TaskId}-${duration}`, AppId: appId, Version: '2023-11-01', Nonce: 'test' }
  event.Signature = sha([...Object.values(event), callbackKey].sort().join(''))
  return event
}

function verifyRequest(req, url, body) {
  const date = req.headers['x-date']
  assert.match(date, /^\d{8}T\d{6}Z$/)
  const day = date.slice(0, 8)
  assert.equal(req.headers['x-content-sha256'], sha(body))
  const fields = ['content-type', 'host', 'x-content-sha256', 'x-date']
  const canonical = [req.method, '/', url.search.slice(1), ...fields.map(field => field + ':' + req.headers[field]),
    '', fields.join(';'), sha(body)].join('\n')
  const scope = `${day}/cn-north-1/rtc/request`
  const key = [day, 'cn-north-1', 'rtc', 'request'].reduce(sign, secret)
  const signature = sign(key, ['HMAC-SHA256', date, scope, sha(canonical)].join('\n')).toString('hex')
  assert.equal(req.headers.authorization,
    `HMAC-SHA256 Credential=${access}/${scope}, SignedHeaders=${fields.join(';')}, Signature=${signature}`)
  assert.equal(url.searchParams.get('Version'), '2023-11-01')
}

function verifyToken(lease) {
  assert.equal(lease.token.slice(0, 27), '001' + appId)
  const token = Buffer.from(lease.token.slice(27), 'base64')
  const size = token.readUInt16LE()
  const message = token.subarray(2, size + 2)
  assert.equal(token.readUInt16LE(size + 2), 32)
  assert.deepEqual(token.subarray(size + 4), sign(appKey, message))
  const issued = message.readUInt32LE(4)
  const expires = message.readUInt32LE(8)
  assert.equal(expires - issued, 90)
  assert.ok(expires > Date.now() / 1000)
  assert.equal(expires * 1000, Date.parse(lease.expiresAt))
  let offset = 12
  function next() {
    const length = message.readUInt16LE(offset)
    offset += 2
    const value = message.toString('utf8', offset, offset + length)
    offset += length
    return value
  }
  assert.match(lease.roomKey, /^[a-f0-9]{32}$/)
  assert.match(lease.rtcUid, /^[a-f0-9]{32}$/)
  assert.equal(next(), lease.roomKey)
  assert.equal(next(), lease.rtcUid)
  assert.equal(message.readUInt16LE(offset), 5)
  offset += 2
  for (let privilege = 0; privilege < 5; privilege++, offset += 6) {
    assert.equal(message.readUInt16LE(offset), privilege)
    assert.equal(message.readUInt32LE(offset + 2), expires)
  }
  assert.equal(offset, message.length)
}

createServer(async (req, res) => {
  const url = new URL(req.url, 'http://127.0.0.1')
  const chunks = []
  for await (const chunk of req) chunks.push(chunk)
  const body = Buffer.concat(chunks).toString()
  try {
    if (objects.has(url.pathname.slice(1))) {
      const wav = objects.get(url.pathname.slice(1))
      res.writeHead(200, { 'Content-Type': 'audio/wav', 'Content-Length': wav.length, 'x-tos-request-id': 'fixture' })
      res.end(wav)
      return
    }
    res.setHeader('Content-Type', 'application/json')
    if (url.pathname === '/recording-fixtures') {
      if (req.method === 'GET') return res.end(JSON.stringify([...tasks.values()]))
      const control = JSON.parse(body)
      const task = [...tasks.values()].find(task => task.RoomId === control.room)
      assert.ok(task, 'No recording task')
      const target = new URL(control.callbackUrl)
      assert.equal(target.hostname, '127.0.0.1')
      const event = recordingEvent(task, Math.max(1, Math.min(20000, (task.EndTime || Date.now()) - task.StartTime)))
      const response = await fetch(target, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(event) })
      const repeated = await fetch(target, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(event) })
      const bad = await fetch(target, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ...event, Signature: '00'.repeat(32) }) })
      res.end(JSON.stringify({ delivered: response.status, duplicate: repeated.status, tampered: bad.status }))
      return
    }
    if (url.pathname === '/fixtures') {
      if (req.method === 'GET') {
        const room = url.searchParams.get('room')
        res.end(JSON.stringify({ banned: bans.has(room), probes: probes.get(room) || 0 }))
      } else {
        const lease = JSON.parse(body)
        verifyToken(lease)
        if (bans.has(lease.roomKey)) res.statusCode = 403
        else {
          if (!rooms.has(lease.roomKey)) rooms.set(lease.roomKey, new Set())
          rooms.get(lease.roomKey).add(lease.rtcUid)
        }
        res.end('{}')
      }
      return
    }
    verifyRequest(req, url, body)
    let result
    if (url.searchParams.get('Action') === 'GetRoomOnlineUsers') {
      assert.equal(req.method, 'GET')
      const query = url.searchParams
      assert.equal(query.get('AppId'), appId)
      assert.equal(query.get('Property'), 'true')
      const room = query.get('RoomId')
      probes.set(room, (probes.get(room) || 0) + 1)
      const users = [...(rooms.get(room) || [])]
      const bots = [...tasks.values()].some(task => task.RoomId === room && task.Status === 2)
        ? [{ UserId: 'fixture-recording-bot', MediaProcessingType: 29 }] : []
      result = { RoomExists: users.length > 0, VisibleUserList: users.map(UserId => ({ UserId })), InvisibleUserList: bots, TotalUser: users.length + bots.length }
    } else if (url.searchParams.get('Action') === 'StartSegment') {
      const request = JSON.parse(body)
      assert.equal(request.AppId, appId)
      assert.equal(request.TargetStreams.StreamList.length, 2)
      assert.deepEqual(request.Control, { Align: true, Mixed: false, IgnoreSilence: false, RedundantDuration: 0 })
      assert.equal(request.FileNameConfig.Pattern, '{TaskId}_{UserId}_{StartTime}_{Duration}')
      if (!tasks.has(request.TaskId)) tasks.set(request.TaskId, { ...request, Status: 2, StartTime: Date.now(), EndTime: 0 })
      result = 'ok'
    } else if (url.searchParams.get('Action') === 'StopSegment') {
      const request = JSON.parse(body)
      const task = tasks.get(request.TaskId)
      if (task) { task.Status = 3; task.EndTime ||= Date.now() }
      result = 'ok'
    } else if (url.searchParams.get('Action') === 'GetSegmentTask') {
      result = { SegmentTask: tasks.get(url.searchParams.get('TaskId')) || { Status: 4 } }
    } else {
      assert.equal(url.searchParams.get('Action'), 'BanRoomUser')
      assert.equal(req.method, 'POST')
      const request = JSON.parse(body)
      assert.equal(request.AppId, appId)
      assert.equal(request.ForbiddenInterval, 180)
      bans.add(request.RoomId)
      rooms.delete(request.RoomId)
      result = { Message: 'success' }
    }
    res.end(JSON.stringify({ Result: result }))
  } catch (error) {
    console.error(error.message)
    res.statusCode = 500
    res.end('{}')
  }
}).listen(Number(process.argv[2] || 18452), '127.0.0.1', () => console.log('RTC mock ready'))
