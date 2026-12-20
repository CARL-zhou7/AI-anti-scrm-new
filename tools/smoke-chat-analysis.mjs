import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { setTimeout as pause } from 'node:timers/promises'

async function until(read, test) {
  const untilAt = Date.now() + 30_000
  do {
    const current = await read()
    if (test(current)) return current
    await pause(150)
  } while (Date.now() < untilAt)
  throw new Error('Timed out waiting for analysis state')
}

export async function runAnalysisSmoke({ BrowserSession, suffix, form, audioFixture }) {
  const a = new BrowserSession()
  const b = new BrowserSession()
  const third = new BrowserSession()
  const base = 'conversation-analyses'
  const fixtures = new URL('/fixtures', process.env.CHAT_SMOKE_PROVIDER || 'http://127.0.0.1:18450')
  assert.ok(['localhost', '127.0.0.1', '[::1]'].includes(fixtures.hostname))
  const counter = () => fetch(fixtures).then(result => result.json())
  const capabilities = await (async () => {
    await Promise.all([a.register('AnalysisA_' + suffix), b.register('AnalysisB_' + suffix), third.register('AnalysisC_' + suffix)])
    await Promise.all([a.confirm(), b.confirm(), third.confirm()])
    return a.request('GET', 'chat/processing')
  })()
  assert.equal(capabilities.analysis, true)
  assert.equal(capabilities.transcription, true)
  async function grant(browser, enabled) {
    const settings = await browser.request('GET', 'chat/consent')
    return browser.write('PUT', 'chat/consent', { recording: false, analysis: enabled, transcription: enabled,
      expectedVersion: settings.version, policyVersion: settings.policyVersion, requestKey: randomUUID() })
  }
  const invitation = await a.write('POST', 'chat/friend-requests', { userId: b.account.id, requestKey: randomUUID() })
  const accepted = await b.write('POST', 'chat/friend-requests/' + invitation.inviteId + '/decision',
    { action: 'ACCEPT', requestKey: randomUUID() })
  const dialogId = accepted.dialogId
  const socketA = await a.connect()
  const socketB = await b.connect()
  async function send(socket, text) {
    const key = randomUUID()
    socket.send({ type: 'message.send', dialogId, requestKey: key, text })
    return (await socket.take('message.ack', item => item.requestKey === key)).messageId
  }
  const old = await send(socketA, '这一条先于授权发送')
  const ffmpeg = process.env.CHAT_SMOKE_FFMPEG
  let beforeConsentVoice
  let directTranscriptPath
  if (ffmpeg) {
    const waveform = audioFixture(ffmpeg, 1)
    beforeConsentVoice = await a.write('POST', 'chat/dialogs/' + dialogId + '/voice-messages', form(waveform, randomUUID()))
    const asrBefore = (await counter()).audio
    const body = { sourceType: 'VOICE', sourceId: beforeConsentVoice.messageId, requestKey: randomUUID() }
    const queued = await b.write('POST', 'chat/transcripts', body)
    directTranscriptPath = 'chat/transcripts/' + queued.transcriptId
    const ready = await until(() => b.request('GET', directTranscriptPath), value => value.status === 'READY')
    assert.equal(ready.utterances[0].text, '这是合成语音转写。')
    assert.equal((await a.write('POST', 'chat/transcripts', { ...body, requestKey: randomUUID() })).transcriptId, queued.transcriptId)
    assert.equal((await counter()).audio - asrBefore, 1)
    await third.write('POST', 'chat/transcripts', body, 404)
    await third.request('GET', directTranscriptPath, 404)
    await a.write('POST', base + '/preview', { sourceType: 'MESSAGES', dialogId, messageIds: [beforeConsentVoice.messageId] }, 403)
  }
  await Promise.all([grant(a, true), grant(b, true)])
  const oldSelection = { sourceType: 'MESSAGES', dialogId, messageIds: [old] }
  await a.write('POST', base + '/preview', oldSelection, 403)
  if (beforeConsentVoice) {
    await a.write('POST', base + '/preview', { ...oldSelection, messageIds: [beforeConsentVoice.messageId] }, 403)
  }
  const first = await send(socketA, '先付保证金才可以提现。编号00000000000。')
  const second = await send(socketA, '🙂今天之内必须办好')
  const thirdLine = await send(socketB, '我现在准备付款')
  const forth = await send(socketB, '我取消付款，先找官方客服')
  const selection = { ...oldSelection, messageIds: [forth, second, first, thirdLine] }
  assert.deepEqual(await a.write('POST', base + '/preview', selection),
    { eligibleMessages: 4, needsTranscription: 0, excludedCalls: 0 })
  const firstMessage = await a.request('GET', 'chat/messages/' + first)
  const lastMessage = await a.request('GET', 'chat/messages/' + forth)
  const range = { sourceType: 'MESSAGES', dialogId, fromAt: firstMessage.sentAt,
    toAt: new Date(Date.parse(lastMessage.sentAt) + 1).toISOString() }
  assert.equal((await a.write('POST', base + '/preview', range)).eligibleMessages, 4)
  await a.write('POST', base + '/preview', { ...range, messageIds: selection.messageIds }, 400)
  await third.write('POST', base + '/preview', selection, 404)
  const submitted = { ...selection, requestKey: randomUUID() }
  const acceptedAnalysis = await a.write('POST', base, submitted, 202)
  assert.equal((await a.write('POST', base, submitted, 202)).analysisId, acceptedAnalysis.analysisId)
  const mine = acceptedAnalysis.analysisId
  const status = (browser, id) => browser.request('GET', base + '/' + id)
  const complete = item => ['COMPLETED', 'FAILED', 'CANCELED'].includes(item.status)
  assert.equal((await until(() => status(a, mine), complete)).status, 'COMPLETED')
  await b.request('GET', base + '/' + mine, 404)
  const aNotices = (await a.request('GET', 'chat/notices')).items
  assert.deepEqual(aNotices.map(item => item.kind), ['RECEIPT'])
  const bNotices = (await b.request('GET', 'chat/notices')).items
  assert.deepEqual(bNotices.map(item => item.kind), ['RISK'])
  assert.deepEqual(await socketA.take('notice.changed', item => item.noticeId),
    { type: 'notice.changed', noticeId: aNotices[0].noticeId })
  assert.deepEqual(await socketB.take('notice.changed', item => item.noticeId),
    { type: 'notice.changed', noticeId: bNotices[0].noticeId })
  const reportUrl = 'chat/reports/' + bNotices[0].reportId
  await a.request('GET', reportUrl, 404)
  await third.request('GET', reportUrl, 404)
  const report = await b.request('GET', reportUrl)
  assert.deepEqual(report.trajectory.map(point => point.score), [45, 60, 80, 60])
  const original = report.evidence.find(item => item.messageId === second)
  assert.equal(original.quoteStart, 1)
  assert.equal(original.quote, '今天之内必须办好')
  assert.equal(report.recommendations.some(item => item.kind === 'TRAINING'), true)
  await b.write('PUT', 'chat/notices/' + bNotices[0].noticeId + '/read', {})
  assert.equal((await b.request('GET', 'chat/notices')).unreadCount, 0)
  const duplicate = await b.write('POST', base, { ...selection, requestKey: randomUUID() }, 202)
  assert.equal((await until(() => status(b, duplicate.analysisId), complete)).status, 'COMPLETED')
  assert.equal((await b.request('GET', 'chat/notices')).items.filter(item => item.kind === 'RISK').length, 1)

  if (ffmpeg) {
    const waveform = audioFixture(ffmpeg, 1)
    const voice = await a.write('POST', 'chat/dialogs/' + dialogId + '/voice-messages', form(waveform, randomUUID()))
    const asrBefore = (await counter()).audio
    const [ta, tb] = await Promise.all([a, b].map(browser => browser.write('POST', 'chat/transcripts',
      { sourceType: 'VOICE', sourceId: voice.messageId, requestKey: randomUUID() })))
    assert.equal(ta.transcriptId, tb.transcriptId)
    const transcriptPath = 'chat/transcripts/' + ta.transcriptId
    const shared = await until(() => b.request('GET', transcriptPath), value => value.status === 'READY')
    assert.equal(shared.utterances[0].text, '这是合成语音转写。')
    assert.equal((await counter()).audio - asrBefore, 1)
    await third.request('GET', transcriptPath, 404)
    await fetch(fixtures, { method: 'POST', body: JSON.stringify({ failAudio: true }) })
    try {
      const missing = await a.write('POST', 'chat/dialogs/' + dialogId + '/voice-messages', form(waveform, randomUUID()))
      const safe = await send(socketB, '这是教学交流，没有付款。')
      const partial = await a.write('POST', base, { ...selection, messageIds: [safe, missing.messageId], requestKey: randomUUID() }, 202)
      const needs = await until(() => status(a, partial.analysisId), item => item.status === 'NEEDS_DECISION')
      assert.equal(needs.gaps[0].retryable, true)
      await a.write('POST', base + '/' + partial.analysisId + '/actions', {
        action: 'CONTINUE_PARTIAL', expectedVersion: needs.version, requestKey: randomUUID(),
      })
      const result = await until(() => status(a, partial.analysisId), complete)
      assert.equal(result.status, 'COMPLETED')
      assert.equal(result.partial, true)
      assert.equal((await a.request('GET', 'chat/notices')).items[0].kind, 'UNCERTAIN')
    } finally { await fetch(fixtures, { method: 'POST', body: JSON.stringify({ failAudio: false }) }) }
  }

  const marker = await send(socketA, '等待撤回测试')
  const beforeDelay = (await counter()).delayed
  const inFlight = await a.write('POST', base, { ...selection, messageIds: [...selection.messageIds, marker], requestKey: randomUUID() }, 202)
  await until(counter, counts => counts.delayed > beforeDelay)
  await grant(b, false)
  await b.request('GET', reportUrl, 404)
  if (directTranscriptPath) {
    assert.equal((await b.request('GET', directTranscriptPath)).status, 'READY')
    await b.write('DELETE', 'chat/messages/' + beforeConsentVoice.messageId)
    await b.request('GET', directTranscriptPath, 404)
    assert.equal((await a.request('GET', directTranscriptPath)).status, 'READY')
  }
  const revoked = await until(() => status(a, inFlight.analysisId), complete)
  assert.equal(revoked.status, 'FAILED')
  assert.equal(revoked.errorCode, 'SOURCE_UNAVAILABLE')
  await grant(b, true)
  await b.request('GET', reportUrl, 404)
  await a.write('POST', base + '/preview', selection, 403)
  console.log('Analysis: frozen selection, F01 score and evidence, private delivery, shared ASR, partial decision and in-flight revocation passed.')
}
