import { expect, it, vi } from 'vitest'
import { joinChatRtc } from '../api/chatRtc'

const { engine, events, handlers, destroyEngine } = vi.hoisted(() => {
  const names = ['onUserPublishStream', 'onRemoteAudioFirstFrame', 'onUserUnpublishStream', 'onUserLeave',
    'onConnectionStateChanged', 'onAutoplayFailed', 'onTokenWillExpire']
  const handlers = new Map<string, (event: object) => void>()
  return {
    events: Object.fromEntries(names.map(name => [name, name])), handlers, destroyEngine: vi.fn(),
    engine: {
      on: (name: string, handler: (event: object) => void) => handlers.set(name, handler),
      removeAllListeners: () => handlers.clear(),
      startAudioCapture: vi.fn(async () => ({})), stopAudioCapture: vi.fn(async () => ({})),
      joinRoom: vi.fn(async () => {}), leaveRoom: vi.fn(async () => {}), publishStream: vi.fn(async () => {}),
      subscribeStream: vi.fn(async () => {}), play: vi.fn(async () => {}), updateToken: vi.fn(async () => {}),
    },
  }
})

vi.mock('@volcengine/rtc', () => ({
  default: { events, createEngine: () => engine, destroyEngine },
  MediaType: { AUDIO: 1, VIDEO: 2 }, StreamIndex: { STREAM_INDEX_MAIN: 0 },
  ConnectionState: { CONNECTION_STATE_CONNECTED: 3, CONNECTION_STATE_RECONNECTED: 5 },
}))

it('publishes audio only, listens to the expected peer, signals decoded audio and leaves on abort', async () => {
  const controller = new AbortController()
  const ready = vi.fn()
  const blocked = vi.fn()
  const lease = { appId: 'app', rtcUid: 'self', remoteRtcUid: 'peer', roomKey: 'room', token: 'token',
    expiresAt: new Date(Date.now() + 90_000).toISOString() }
  const { playAudio } = await joinChatRtc(lease, { signal: controller.signal, ready, autoplayBlocked: blocked,
    refresh: async () => lease, failed: vi.fn() })
  try {
    expect(engine.startAudioCapture).toHaveBeenCalledOnce()
    expect(engine.joinRoom).toHaveBeenCalledWith('token', 'room', { userId: 'self' }, {
      isAutoPublish: false, isAutoSubscribeAudio: false, isAutoSubscribeVideo: false,
    })
    expect(engine.publishStream).toHaveBeenCalledWith(1)
    const emit = (event: string, data: object) => handlers.get(event)!(data)
    emit('onUserPublishStream', { userId: 'stranger', mediaType: 1 })
    emit('onUserPublishStream', { userId: 'peer', mediaType: 2 })
    expect(engine.subscribeStream).not.toHaveBeenCalled()
    emit('onUserPublishStream', { userId: 'peer', mediaType: 3 })
    expect(engine.subscribeStream).toHaveBeenCalledWith('peer', 1)
    emit('onRemoteAudioFirstFrame', { userId: 'stranger', isScreen: false })
    emit('onRemoteAudioFirstFrame', { userId: 'peer', isScreen: true })
    expect(ready).not.toHaveBeenCalled()
    emit('onRemoteAudioFirstFrame', { userId: 'peer', isScreen: false })
    expect(ready).toHaveBeenLastCalledWith(true)
    emit('onAutoplayFailed', { userId: 'peer', kind: 'audio' })
    expect(blocked).toHaveBeenCalledWith(true)
    await playAudio()
    expect(engine.play).toHaveBeenCalledWith('peer', 1, 0)
    emit('onUserLeave', { userInfo: { userId: 'peer' } })
    expect(ready).toHaveBeenLastCalledWith(false)
  } finally { controller.abort() }
  await vi.waitFor(() => expect(destroyEngine).toHaveBeenCalledOnce())
  expect(engine.stopAudioCapture).toHaveBeenCalledOnce()
  expect(engine.leaveRoom).toHaveBeenCalledOnce()
})
