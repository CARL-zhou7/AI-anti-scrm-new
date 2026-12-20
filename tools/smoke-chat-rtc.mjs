import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { setTimeout as delay } from 'node:timers/promises'

export async function runRtcSmoke({ BrowserSession, suffix }) {
  const mock = new URL(`http://127.0.0.1:${Number(process.env.CHAT_SMOKE_RTC_PORT || 18452)}/fixtures`)
  const route = 'chat/calls'
  const [caller, callee, other] = Array.from({ length: 3 }, () => new BrowserSession())
  for (const [index, user] of [caller, callee, other].entries()) {
    await user.register(`Rtc${index}_${suffix}`)
    await user.confirm()
  }
  assert.equal((await caller.request('GET', 'chat/processing')).rtcEnabled, true)
  async function friends(user, peer) {
    const invite = await user.write('POST', 'chat/friend-requests', { userId: peer.account.id, requestKey: randomUUID() })
    return (await peer.write('POST', `chat/friend-requests/${invite.inviteId}/decision`,
      { action: 'ACCEPT', requestKey: randomUUID() })).dialogId
  }
  const dialogId = await friends(caller, callee)
  const otherDialog = await friends(other, callee)
  const dial = (dialog, deviceKey) => ({ dialogId: dialog, deviceKey, requestKey: randomUUID() })
  const device1 = randomUUID()
  const device2 = randomUUID()
  const device3 = randomUUID()
  const callBody = dial(dialogId, device1)
  const callAction = (call, action, deviceKey) => ({ action, deviceKey, expectedVersion: call.version, requestKey: randomUUID() })
  const disclosurePath = route + '/disclosure'
  const { version } = await caller.request('GET', disclosurePath)
  const disclose = (user, acknowledged = true) => user.write('PUT', disclosurePath, { version, acknowledged })
  assert.equal((await caller.write('POST', route, callBody, 403)).code, 'CONSENT_REQUIRED')
  await disclose(caller)
  await caller.write('POST', route, callBody, 403)
  await disclose(callee)
  await disclose(other)
  const socket = await callee.connect()
  const ringing = await caller.write('POST', route, callBody)
  assert.equal(ringing.status, 'RINGING')
  assert.equal(ringing.recordingStatus, 'OFF')
  assert.equal(ringing.peerUsername, callee.account.username)
  assert.equal((await socket.take('call.changed', frame => frame.callId === ringing.callId)).version, ringing.version)
  assert.deepEqual(await caller.write('POST', route, callBody), ringing)
  const path = `${route}/${ringing.callId}`
  const creds = path + '/credentials'
  await other.request('GET', path, 404)
  await caller.write('POST', creds, { deviceKey: device1 }, 409)
  const busy = await other.write('POST', route, dial(otherDialog, randomUUID()))
  assert.equal(busy.status, 'BUSY')
  const requests = [device2, device3].map(device => callAction(ringing, 'ACCEPT', device))
  const race = await Promise.allSettled(requests.map(request => callee.write('POST', path + '/actions', request)))
  const winningIndex = race.findIndex(result => result.status === 'fulfilled')
  assert.ok(winningIndex >= 0, race.map(result => result.reason?.message).join('; '))
  const losingIndex = 1 - winningIndex
  assert.equal(race[losingIndex].reason?.actual, 409)
  const winner = requests[winningIndex]
  const loser = requests[losingIndex]
  const start = race[winningIndex].value
  assert.equal(start.status, 'CONNECTING')
  assert.deepEqual(await callee.write('POST', path + '/actions', winner), start)
  assert.equal((await callee.write('POST', path + '/actions', loser, 409)).code, 'VERSION_CONFLICT')
  await callee.write('POST', creds, { deviceKey: loser.deviceKey }, 403)
  const [leaseA, leaseB] = await Promise.all([
    caller.write('POST', creds, { deviceKey: device1 }), callee.write('POST', creds, { deviceKey: winner.deviceKey }),
  ])
  assert.equal(leaseA.roomKey, leaseB.roomKey)
  assert.notEqual(leaseA.rtcUid, leaseB.rtcUid)
  assert.equal(leaseA.remoteRtcUid, leaseB.rtcUid)
  assert.equal(leaseB.remoteRtcUid, leaseA.rtcUid)
  const checkedMock = async (lease, expected) => {
    const response = await fetch(mock, { method: 'POST', body: JSON.stringify(lease), signal: AbortSignal.timeout(4000) })
    assert.equal(response.status, expected)
  }
  const room = new URL(mock)
  room.searchParams.set('room', leaseA.roomKey)
  const checkRoom = async () => (await fetch(room, { signal: AbortSignal.timeout(4000) })).json()
  async function waitFor(probe, timeout = 5500) {
    const end = Date.now() + timeout
    do {
      const match = await probe()
      if (match) return match
      await delay(100)
    } while (Date.now() < end)
    throw new Error('RTC transition timed out')
  }
  const checkCall = () => caller.request('GET', path)
  const ready = path + '/media-readiness'
  await caller.write('PUT', ready, { deviceKey: device1, ready: true })
  assert.equal((await callee.write('PUT', ready, { deviceKey: winner.deviceKey, ready: true })).status, 'CONNECTING')
  await checkedMock(leaseA, 200)
  const before = (await checkRoom()).probes
  await waitFor(async () => (await checkRoom()).probes > before + 1)
  assert.equal((await checkCall()).status, 'CONNECTING')
  await checkedMock(leaseB, 200)
  const active = await waitFor(async () => {
    const call = await checkCall()
    return call.status === 'ACTIVE' && call
  })
  await callee.write('POST', path + '/actions', callAction(active, 'HANGUP', loser.deviceKey), 403)
  const hang = callAction(active, 'HANGUP', device1)
  const ended = await caller.write('POST', path + '/actions', hang)
  assert.equal(ended.status, 'ENDED')
  assert.equal(ended.endReason, 'HANGUP')
  assert.deepEqual(await caller.write('POST', path + '/actions', hang), ended)
  await caller.write('POST', creds, { deviceKey: device1 }, 409)
  await waitFor(async () => (await checkRoom()).banned)
  await checkedMock(leaseA, 403)
  const messages = `chat/dialogs/${dialogId}/messages`
  assert.equal((await callee.request('GET', messages)).items.filter(m => m.kind === 'CALL' && m.callId === ended.callId).length, 1)
  await caller.write('DELETE', path)
  await caller.write('DELETE', path)
  await caller.request('GET', path, 404)
  assert.equal((await callee.request('GET', path)).status, 'ENDED')
  assert.ok(!(await caller.request('GET', messages)).items.some(m => m.callId === ended.callId))
  const revoked = await caller.write('POST', route, dial(dialogId, device1))
  await disclose(callee, false)
  await disclose(callee)
  await waitFor(async () => (await caller.request('GET', `${route}/${revoked.callId}`)).endReason === 'MEDIA_PERMISSION_ENDED')
  const next = await caller.write('POST', route, dial(dialogId, device1))
  const friend = (await caller.request('GET', 'chat/friends')).items.find(item => item.dialogId === dialogId)
  assert.ok(friend)
  await caller.write('DELETE', `chat/friends/${callee.account.id}?dialogId=${dialogId}&requestNo=${friend.requestNo}`)
  assert.equal((await caller.request('GET', `${route}/${next.callId}`)).endReason, 'FRIENDSHIP_ENDED')
  console.log('RTC: disclosure, signaling, busy, device binding, checked membership, room closure, history and revocation passed.')
}
