import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { setTimeout as delay } from 'node:timers/promises'

export async function runRecordingSmoke({ BrowserSession, suffix, origin }) {
  const mock = `http://127.0.0.1:${Number(process.env.CHAT_SMOKE_RTC_PORT || 18552)}`
  const [a, b, other] = Array.from({ length: 3 }, () => new BrowserSession())
  for (const [index, user] of [a, b, other].entries()) {
    await user.register(`Record${index}_${suffix}`)
    await user.confirm()
    const consent = await user.request('GET', 'chat/consent')
    await user.write('PUT', 'chat/consent', { policyVersion: consent.policyVersion, recording: false, transcription: true, analysis: true,
      expectedVersion: consent.version, requestKey: randomUUID() })
    const disclosure = await user.request('GET', 'chat/calls/disclosure')
    await user.write('PUT', 'chat/calls/disclosure', { version: disclosure.version, acknowledged: true })
  }
  const invite = await a.write('POST', 'chat/friend-requests', { userId: b.account.id, requestKey: randomUUID() })
  const { dialogId } = await b.write('POST', `chat/friend-requests/${invite.inviteId}/decision`, { action: 'ACCEPT', requestKey: randomUUID() })
  const da = randomUUID(), db = randomUUID()
  async function until(read, check, timeout = 18000) {
    const end = Date.now() + timeout
    do { const value = await read(); if (check(value)) return value; await delay(200) } while (Date.now() < end)
    throw new Error('Call recording state timed out')
  }
  const tasks = () => fetch(mock + '/recording-fixtures').then(reply => reply.json())
  async function connected() {
    let call = await a.write('POST', 'chat/calls', { dialogId, deviceKey: da, requestKey: randomUUID() })
    const path = `chat/calls/${call.callId}`
    await b.write('POST', path + '/actions', { action: 'ACCEPT', deviceKey: db, expectedVersion: call.version, requestKey: randomUUID() })
    const leases = await Promise.all([a.write('POST', path + '/credentials', { deviceKey: da }), b.write('POST', path + '/credentials', { deviceKey: db })])
    for (const lease of leases) assert.equal((await fetch(mock + '/fixtures', { method: 'POST', body: JSON.stringify(lease) })).status, 200)
    await a.write('PUT', path + '/media-readiness', { deviceKey: da, ready: true })
    await b.write('PUT', path + '/media-readiness', { deviceKey: db, ready: true })
    call = await until(() => a.request('GET', path), call => call.status === 'ACTIVE')
    assert.equal(call.recordingEnabled, true)
    return { path, call, room: leases[0].roomKey }
  }
  async function choose(user, path, deviceKey, agreed, expected = 200) {
    const call = await user.request('GET', path)
    return user.write('PUT', path + '/recording-consent', { deviceKey, agreed, expectedVersion: call.version, requestKey: randomUUID() }, expected)
  }
  async function action(user, path, deviceKey, action) {
    const call = await user.request('GET', path)
    return user.write('POST', path + '/actions', { deviceKey, action, expectedVersion: call.version, requestKey: randomUUID() })
  }
  const first = await connected()
  assert.equal(first.call.recordingStatus, 'OFF')
  assert.ok(!(await tasks()).some(task => task.RoomId === first.room), 'Recording started without consent')
  await other.request('GET', first.path + '/recording', 404)
  await choose(a, first.path, randomUUID(), true, 403)
  await choose(a, first.path, da, false)
  const waiting = await choose(b, first.path, db, true)
  assert.equal(waiting.recordingStatus, 'PENDING')
  assert.ok(!(await tasks()).some(task => task.RoomId === first.room), 'One consent started recording')
  await choose(a, first.path, da, true)
  await until(() => a.request('GET', first.path), call => call.recordingStatus === 'RECORDING')
  await delay(2100)
  assert.equal((await a.request('GET', first.path)).status, 'ACTIVE', 'The service recorder must not terminate the call as a third participant')
  const ended = await action(a, first.path, da, 'HANGUP')
  assert.equal(ended.status, 'ENDED')
  assert.equal(ended.recordingStatus, 'FINALIZING')
  const selection = { sourceType: 'CALL', callId: ended.callId, requestKey: randomUUID() }
  const analysis = await a.write('POST', 'conversation-analyses', selection, 202)
  assert.equal((await a.write('POST', 'conversation-analyses', { ...selection, requestKey: randomUUID() }, 202)).analysisId, analysis.analysisId)
  await until(tasks, items => items.find(task => task.RoomId === first.room)?.Status === 3)
  const delivered = await (await fetch(mock + '/recording-fixtures', { method: 'POST', body: JSON.stringify({ room: first.room,
    callbackUrl: new URL('/anti.scam/v1/chat/rtc/recording-callback', origin).href }) })).json()
  assert.deepEqual(delivered, { delivered: 200, duplicate: 200, tampered: 403 })
  const recording = await until(() => a.request('GET', first.path + '/recording'), recording => recording.slices.length === 2)
  assert.equal(new Set(recording.slices.map(slice => slice.speakerId)).size, 2)
  const segment = recording.slices[0]
  const audioPath = `${first.path}/recording/slices/${segment.sliceId}/audio`
  const single = await a.request('GET', audioPath)
  const mixed = await a.request('GET', audioPath + '?mixed=true')
  assert.equal(single.subarray(0, 4).toString(), 'RIFF')
  assert.equal(single.readInt16LE(44), 1000)
  assert.equal(mixed.readInt16LE(44), 3000)
  await other.request('GET', audioPath, 404)
  await until(() => a.request('GET', first.path), call => ['READY', 'PARTIAL'].includes(call.recordingStatus), 80000)
  const progressPath = 'conversation-analyses/' + analysis.analysisId
  let progress = await until(() => a.request('GET', progressPath), result => ['NEEDS_DECISION', 'COMPLETED', 'FAILED'].includes(result.status))
  assert.notEqual(progress.status, 'FAILED', JSON.stringify(progress))
  if (progress.status === 'NEEDS_DECISION') {
    assert.ok(progress.gaps.some(gap => gap.reason === 'RECORDING_GAP'))
    progress = await a.write('POST', progressPath + '/actions', { action: 'CONTINUE_PARTIAL', expectedVersion: progress.version, requestKey: randomUUID() })
    await until(() => a.request('GET', progressPath), result => result.status === 'COMPLETED')
  }
  const noticesA = (await a.request('GET', 'chat/notices')).items
  const noticesB = (await b.request('GET', 'chat/notices')).items
  assert.equal(noticesA[0].kind, 'RECEIPT')
  assert.equal(noticesA[0].reportId, undefined)
  const reportId = noticesB.find(item => item.kind === 'RISK').reportId
  const report = await b.request('GET', 'chat/reports/' + reportId)
  assert.equal(report.sourceType, 'CALL')
  assert.equal(report.score, 65)
  assert.ok(report.evidence.length >= 2)
  assert.ok(report.evidence.every(item => item.kind === 'CALL' && item.callId === ended.callId && item.utteranceId && item.endMs > item.startMs))
  await a.request('GET', 'chat/reports/' + reportId, 404)
  await other.request('GET', 'chat/reports/' + reportId, 404)
  const previousConsent = await b.request('GET', 'chat/consent')
  await b.write('PUT', 'chat/consent', { recording: false, transcription: false, analysis: false,
    policyVersion: previousConsent.policyVersion, expectedVersion: previousConsent.version, requestKey: randomUUID() })
  assert.ok((await a.request('GET', first.path + '/recording')).slices.every(slice => slice.text == null), 'Withdrawn ASR consent leaked cached text')
  await b.request('GET', 'chat/reports/' + reportId, 404)
  const revokedConsent = await b.request('GET', 'chat/consent')
  await b.write('PUT', 'chat/consent', { recording: false, transcription: true, analysis: true,
    policyVersion: revokedConsent.policyVersion, expectedVersion: revokedConsent.version, requestKey: randomUUID() })
  await b.write('DELETE', first.path)
  await b.request('GET', 'chat/reports/' + reportId, 404)
  assert.equal((await a.request('GET', first.path + '/recording')).slices.length, 2)

  const second = await connected()
  await choose(a, second.path, da, true)
  await choose(b, second.path, db, true)
  await until(() => a.request('GET', second.path), call => call.recordingStatus === 'RECORDING')
  const stopped = await action(b, second.path, db, 'STOP_RECORDING')
  assert.equal(stopped.status, 'ACTIVE')
  assert.equal(stopped.recordingStatus, 'FINALIZING')
  assert.equal((await a.request('GET', second.path)).status, 'ACTIVE')
  await action(a, second.path, da, 'HANGUP')
  console.log('Call recording: double consent, decline then enable, service bot, hangup, signed callback/replay, private playback/mix, deferred analysis, targeted notices, ASR consent withdrawal, source hiding and independent stop passed.')
}
