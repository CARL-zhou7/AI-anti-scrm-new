import { computed, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import { chatApi, type CallAction, type CallDisclosure, type ChatCall } from '../api/chat'
import { ApiError } from '../api/http'
import { newChatUuid } from '../utils/chatUuid'
import { useChatConnection } from './chatConnection'

const live = (call?: ChatCall) => Boolean(call && !call.endedAt)

export const useChatCalls = defineStore('chat-calls', () => {
  const socket = useChatConnection()
  const enabled = ref(false)
  const disclosure = ref<CallDisclosure>()
  const current = ref<ChatCall>()
  const ownerId = ref<string>()
  const busy = ref(false)
  const error = ref('')
  const audioBlocked = ref(false)
  const mediaConnected = ref(false)
  const ownsCall = computed(() => current.value?.callId !== undefined && current.value.callId === ownerId.value)
  const active = computed(() => live(current.value))
  let account: string | undefined
  let epoch = 0
  let deviceKey = ''
  let ending = false
  let media: AbortController | undefined
  let play: (() => Promise<void>) | undefined
  let outgoing: { dialogId: string; requestKey: string } | undefined

  function clearMedia() {
    const previous = media
    media = undefined
    previous?.abort()
    play = undefined
    mediaConnected.value = false
    audioBlocked.value = false
  }

  function stop() {
    epoch++
    clearMedia()
    account = undefined
    deviceKey = ''
    ownerId.value = undefined
    disclosure.value = undefined
    enabled.value = false
    current.value = undefined
    error.value = ''
    busy.value = false
    ending = false
    outgoing = undefined
  }

  async function initialize(id: string) {
    if (account === id) return
    stop()
    account = id
    const generation = epoch
    try {
      const state = await chatApi.processing()
      if (generation !== epoch || !state.rtcEnabled) return
      enabled.value = true
      deviceKey = newChatUuid()
      const accepted = await chatApi.disclosure()
      if (generation !== epoch) return
      disclosure.value = accepted
      await refresh()
    } catch (problem) { if (generation === epoch) announce(problem) }
  }

  async function updateDisclosure(accepted: boolean) {
    const old = disclosure.value
    if (!old) return
    await run(async () => {
      const generation = epoch
      try {
        const result = await chatApi.updateDisclosure(old.version, accepted)
        if (generation !== epoch) return
        disclosure.value = result
        if (!accepted) {
          ending = true
          clearMedia()
        }
      } catch (e) {
        if (e instanceof ApiError && e.status === 409) {
          const latest = await chatApi.disclosure()
          if (generation === epoch) disclosure.value = latest
        }
        throw e
      }
    })
  }

  async function refresh() {
    if (!enabled.value || !account) return
    const generation = epoch
    try {
      const result = await chatApi.calls({ activeOnly: 'true' })
      if (generation !== epoch) return
      if (result.items[0]) apply(result.items[0])
      else if (current.value && (live(current.value) || current.value.recordingStatus === 'FINALIZING')) {
        const existing = await chatApi.call(current.value.callId)
        if (generation === epoch) apply(existing)
      }
    } catch (problem) { if (generation === epoch) announce(problem) }
  }

  function apply(call: ChatCall) {
    const previous = current.value
    if (previous?.callId === call.callId && BigInt(previous.version) > BigInt(call.version)) return
    if (previous?.callId !== call.callId && live(previous) && !live(call)) return
    if (previous?.callId !== call.callId) {
      clearMedia()
      ending = false
      if (ownerId.value !== call.callId) ownerId.value = undefined
    }
    if (outgoing?.dialogId === call.dialogId && call.callerId === account && live(call)) ownerId.value = call.callId
    current.value = call
    if (!live(call)) {
      clearMedia()
      ownerId.value = undefined
    } else if (ownsCall.value && call.status !== 'RINGING' && !ending) void join(call)
  }

  async function dial(dialogId: string) {
    if (!enabled.value || !disclosure.value?.acknowledged || active.value || !deviceKey) return
    await run(async () => {
      if (outgoing?.dialogId !== dialogId) outgoing = { dialogId, requestKey: newChatUuid() }
      const generation = epoch
      try {
        const call = await chatApi.dial(dialogId, deviceKey, outgoing.requestKey)
        if (generation !== epoch) return
        if (live(call)) ownerId.value = call.callId
        outgoing = undefined
        apply(call)
      } catch (problem) {
        if (generation === epoch && (!(problem instanceof ApiError) || problem.status !== 0)) outgoing = undefined
        throw problem
      }
    })
  }

  async function action(command: CallAction) {
    const call = current.value
    if (!call || !live(call)) return
    await run(async () => {
      const generation = epoch
      const key = newChatUuid()
      if (command === 'HANGUP') {
        ending = true
        clearMedia()
      }
      const accepting = command === 'ACCEPT'
      if (accepting) ownerId.value = call.callId
      try {
        try {
          const changed = await chatApi.callAction(call, command, deviceKey, key)
          if (generation === epoch) apply(changed)
        } catch (problem) {
          if (!(problem instanceof ApiError) || problem.status !== 409 && problem.status !== 0) throw problem
          const latest = await chatApi.call(call.callId)
          if (generation !== epoch) return
          apply(latest)
          if (command === 'HANGUP' && live(latest)) {
            const changed = await chatApi.callAction(latest, command, deviceKey,
              latest.version === call.version ? key : newChatUuid())
            if (generation === epoch) apply(changed)
          } else if (accepting && latest.status === 'RINGING') throw problem
        }
      } catch (problem) {
        if (generation === epoch && accepting && current.value?.status === 'RINGING') ownerId.value = undefined
        throw problem
      }
    })
  }

  async function join(call: ChatCall) {
    if (media) return
    const controller = new AbortController()
    media = controller
    const generation = epoch
    const device = deviceKey
    const lease = () => chatApi.callCredential(call.callId, device)
    const isCurrent = () => !controller.signal.aborted && generation === epoch
    let readied = false
    let sendingReady = false
    let latestReady = false

    async function flushReady() {
      if (sendingReady) return
      sendingReady = true
      try {
        while (isCurrent() && latestReady !== readied) {
          const value = latestReady
          const changed = await chatApi.callReady(call.callId, device, value)
          if (!isCurrent()) return
          readied = value
          apply(changed)
        }
      } catch (problem) {
        if (isCurrent()) announce(problem)
      } finally { sendingReady = false }
    }

    try {
      const first = await lease()
      if (!isCurrent()) return
      const { joinChatRtc } = await import('../api/chatRtc')
      const result = await joinChatRtc(first, {
        signal: controller.signal, refresh: lease,
        ready(value) {
          if (!isCurrent()) return
          mediaConnected.value = value
          latestReady = value
          void flushReady()
        },
        autoplayBlocked(value) { if (!controller.signal.aborted) audioBlocked.value = value },
        failed() {
          if (!controller.signal.aborted) {
            void endBrokenMedia(call.callId)
          }
        },
      })
      if (!controller.signal.aborted) play = result.playAudio
    } catch (problem) {
      if (controller.signal.aborted || generation !== epoch) return
      if (problem instanceof ApiError && problem.status === 403) {
        ownerId.value = undefined
        clearMedia()
        return
      }
      await endBrokenMedia(call.callId)
    }
  }

  async function endBrokenMedia(callId: string) {
    if (current.value?.callId !== callId) return
    clearMedia()
    ending = true
    const generation = epoch
    const isCurrent = () => generation === epoch && current.value?.callId === callId
    if (live(current.value)) {
      try {
        const latest = await chatApi.call(callId)
        if (isCurrent() && live(latest)) {
          const changed = await chatApi.callAction(latest, 'HANGUP', deviceKey, newChatUuid())
          if (isCurrent()) apply(changed)
        }
      } catch { /* The server will also close a room without a live pair. */ }
    }
    if (isCurrent()) error.value = '语音连接失败，请检查麦克风权限和网络。'
  }

  async function resumeAudio() {
    if (!play) return
    try { await play(); audioBlocked.value = false }
    catch { error.value = '浏览器无法播放语音，请检查声音权限。' }
  }

  async function chooseRecording(agreed: boolean) {
    const call = current.value
    if (!call || call.status !== 'ACTIVE' || !ownsCall.value) return
    const generation = epoch
    await run(async () => {
      try {
        const changed = await chatApi.recordingChoice(call, deviceKey, agreed, newChatUuid())
        if (generation === epoch) apply(changed)
      } catch (problem) {
        if (!(problem instanceof ApiError) || problem.status !== 409) throw problem
        const latest = await chatApi.call(call.callId)
        if (generation !== epoch) return
        apply(latest)
        if (latest.status === 'ACTIVE' && ['OFF', 'PENDING'].includes(latest.recordingStatus)) {
          const changed = await chatApi.recordingChoice(latest, deviceKey, agreed, newChatUuid())
          if (generation === epoch) apply(changed)
        }
      }
    })
  }

  async function run(operation: () => Promise<void>) {
    if (busy.value) return
    busy.value = true
    error.value = ''
    const generation = epoch
    try { await operation() }
    catch (problem) { if (generation === epoch) announce(problem) }
    finally { if (generation === epoch) busy.value = false }
  }

  function announce(problem: unknown) {
    error.value = problem instanceof Error ? problem.message : '语音通话暂时不可用。'
  }

  function dismiss() {
    if (!active.value) {
      current.value = undefined
      error.value = ''
    }
  }

  watch(() => socket.frame, frame => {
    if (!enabled.value || !account || !frame) return
    if (frame.type === 'session.ready') { void refresh(); return }
    if (frame.type !== 'call.changed') return
    const generation = epoch
    void chatApi.call(frame.callId).then(call => {
      if (generation === epoch) apply(call)
    }).catch(problem => {
      if (generation === epoch && !(problem instanceof ApiError && problem.status === 404)) announce(problem)
    })
  }, { flush: 'sync' })

  return { enabled, disclosure, current, ownerId, busy, error, active, ownsCall, audioBlocked, mediaConnected,
    initialize, stop, refresh, updateDisclosure, dial, action, chooseRecording, resumeAudio, dismiss }
})
