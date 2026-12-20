import type { CallCredential } from './chat'

type RtcOptions = {
  signal: AbortSignal
  refresh: () => Promise<CallCredential>
  ready: (value: boolean) => void
  autoplayBlocked: (value: boolean) => void
  failed: () => void
}

export async function joinChatRtc(initial: CallCredential, options: RtcOptions) {
  const { default: sdk, MediaType, StreamIndex, ConnectionState } = await import('@volcengine/rtc')
  options.signal.throwIfAborted()
  const engine = sdk.createEngine(initial.appId)
  const peer = initial.remoteRtcUid
  let published = false
  let received = false
  let connected = true
  let ready = false
  let subscribing = false
  let refreshing = false
  let stopped = false
  let renewal: ReturnType<typeof setTimeout> | undefined

  function updateReady() {
    const current = connected && published && received
    if (current !== ready && !options.signal.aborted) {
      ready = current
      options.ready(current)
    }
  }

  async function stop() {
    if (stopped) return
    stopped = true
    clearTimeout(renewal)
    engine.removeAllListeners()
    try { await engine.stopAudioCapture() }
    catch { /* The engine may have ended its capture already. */ }
    try { await engine.leaveRoom() }
    catch { /* Join can still be pending when the page closes. */ }
    try { sdk.destroyEngine(engine) }
    catch { /* The engine may be gone after leaving. */ }
  }

  options.signal.addEventListener('abort', () => { void stop() }, { once: true })

  function schedule(expiration: string) {
    clearTimeout(renewal)
    renewal = setTimeout(renew, Math.max(5000, Date.parse(expiration) - Date.now() - 32_000))
  }

  async function renew() {
    if (refreshing || stopped || options.signal.aborted) return
    refreshing = true
    try {
      const next = await options.refresh()
      options.signal.throwIfAborted()
      await engine.updateToken(next.token)
      if (!options.signal.aborted) schedule(next.expiresAt)
    } catch {
      if (!options.signal.aborted) options.failed()
    } finally { refreshing = false }
  }

  engine.on(sdk.events.onUserPublishStream, event => {
    if (event.userId !== peer || !(event.mediaType & MediaType.AUDIO) || subscribing || received || stopped) return
    subscribing = true
    void engine.subscribeStream(peer, MediaType.AUDIO)
      .catch(() => {
        if (!stopped && !options.signal.aborted) options.failed()
      }).finally(() => { subscribing = false })
  })
  engine.on(sdk.events.onRemoteAudioFirstFrame, event => {
    if (event.userId !== peer || event.isScreen) return
    received = true
    updateReady()
  })
  engine.on(sdk.events.onUserUnpublishStream, event => {
    if (event.userId !== peer || !(event.mediaType & MediaType.AUDIO)) return
    received = false
    updateReady()
  })
  engine.on(sdk.events.onUserLeave, event => {
    if (event.userInfo.userId !== peer) return
    received = false
    updateReady()
  })
  engine.on(sdk.events.onConnectionStateChanged, event => {
    connected = event.state === ConnectionState.CONNECTION_STATE_CONNECTED || event.state === ConnectionState.CONNECTION_STATE_RECONNECTED
    updateReady()
  })
  engine.on(sdk.events.onAutoplayFailed, event => {
    if (event.userId === peer && event.kind === 'audio') options.autoplayBlocked(true)
  })
  engine.on(sdk.events.onTokenWillExpire, () => { void renew() })

  try {
    await engine.startAudioCapture()
    options.signal.throwIfAborted()
    await engine.joinRoom(initial.token, initial.roomKey, { userId: initial.rtcUid }, {
      isAutoPublish: false, isAutoSubscribeAudio: false, isAutoSubscribeVideo: false,
    })
    options.signal.throwIfAborted()
    await engine.publishStream(MediaType.AUDIO)
    options.signal.throwIfAborted()
    published = true
    updateReady()
    schedule(initial.expiresAt)
    return { async playAudio() { await engine.play(peer, MediaType.AUDIO, StreamIndex.STREAM_INDEX_MAIN) } }
  } catch (error) {
    await stop()
    throw error
  }
}
