<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import { useChatCalls } from '../stores/chatCalls'
import { useChatConnection } from '../stores/chatConnection'

const props = defineProps<{ accountId: string }>()
const connection = useChatConnection()
const calls = useChatCalls()
const alerts = ref<{ id: string; label: string; to: RouteLocationRaw }[]>([])
const latestAlert = ref<{ id: string; label: string }>()
const seen = new Set<string>()
const timers = new Map<string, ReturnType<typeof setTimeout>>()
let audio: AudioContext | undefined
let nextTone = 0

function unlockSound() {
  if (typeof AudioContext === 'undefined') return
  try {
    audio ??= new AudioContext()
    if (audio.state === 'suspended') void audio.resume().catch(() => {})
  } catch { /* Visual notifications remain available if audio is blocked. */ }
}

function playSound(incomingCall = false) {
  if (document.visibilityState === 'hidden' || !audio || audio.state !== 'running') return
  const start = Math.max(audio.currentTime, nextTone)
  const oscillator = audio.createOscillator()
  const gain = audio.createGain()
  oscillator.frequency.setValueAtTime(incomingCall ? 620 : 800, start)
  oscillator.frequency.setValueAtTime(incomingCall ? 820 : 1040, start + 0.075)
  gain.gain.setValueAtTime(0, start)
  gain.gain.linearRampToValueAtTime(0.15, start + 0.015)
  gain.gain.exponentialRampToValueAtTime(0.001, start + 0.18)
  oscillator.connect(gain).connect(audio.destination)
  oscillator.start(start)
  oscillator.stop(start + 0.18)
  nextTone = start + 0.20
}

function first(id: string) {
  if (seen.has(id)) return false
  seen.add(id)
  if (seen.size > 200) seen.delete(seen.values().next().value!)
  return true
}

function dismiss(id: string) {
  clearTimeout(timers.get(id))
  timers.delete(id)
  alerts.value = alerts.value.filter(alert => alert.id !== id)
}

function notify(id: string, label: string, query: { dialog: string } | { panel: 'contacts' | 'notices' }) {
  if (!first(id)) return
  if (alerts.value.length >= 3) dismiss(alerts.value[0]!.id)
  alerts.value.push({ id, label, to: { path: '/chat', query } })
  latestAlert.value = { id, label }
  timers.set(id, setTimeout(() => dismiss(id), 8_000))
  playSound()
}

watch(() => connection.frame, frame => {
  if (frame?.type === 'message.created') {
    const { authorId, kind, messageId, dialogId } = frame.message
    if (authorId !== props.accountId && kind !== 'CALL') {
      notify(`message:${messageId}`, kind === 'VOICE' ? '收到一条语音消息' : '收到一条新消息', { dialog: dialogId })
    }
  } else if (frame?.type === 'contact.changed' && frame.inviteId && frame.inviteStatus && frame.peerUsername) {
    const label = {
      PENDING: `${frame.peerUsername} 发来了好友申请`,
      ACCEPTED: `${frame.peerUsername} 同意了好友申请`,
      REJECTED: `${frame.peerUsername} 拒绝了好友申请`,
    }[frame.inviteStatus]
    notify(`invite:${frame.inviteId}:${frame.inviteStatus}`, label, { panel: 'contacts' })
  } else if (frame?.type === 'notice.changed' && frame.noticeId) {
    notify(`notice:${frame.noticeId}`, '收到一条知御官方通告', { panel: 'notices' })
  }
}, { flush: 'sync' })

watch(() => calls.current, call => {
  if (call?.status === 'RINGING' && call.calleeId === props.accountId && first(`call:${call.callId}`)) playSound(true)
}, { immediate: true })

onMounted(() => {
  if (navigator.userActivation?.hasBeenActive) unlockSound()
  window.addEventListener('pointerup', unlockSound, true)
  window.addEventListener('keydown', unlockSound, true)
})
onBeforeUnmount(() => {
  window.removeEventListener('pointerup', unlockSound, true)
  window.removeEventListener('keydown', unlockSound, true)
  timers.forEach(timer => clearTimeout(timer))
  if (audio) void audio.close().catch(() => {})
})
</script>

<template>
  <div class="chat-alerts" aria-label="聊天通知">
    <span class="chat-alert-live" role="status"><span v-if="latestAlert" :key="latestAlert.id">{{ latestAlert.label }}</span></span>
    <div v-for="alert in alerts" :key="alert.id" class="chat-alert">
      <RouterLink :to="alert.to" @click="dismiss(alert.id)">{{ alert.label }}</RouterLink>
      <button type="button" class="text-button" :aria-label="'关闭通知 ' + alert.label" @click="dismiss(alert.id)">关闭</button>
    </div>
  </div>
</template>

<style scoped>
.chat-alerts { position:fixed; top:72px; right:18px; z-index:40; width:min(340px,calc(100vw - 36px)); pointer-events:none; }
.chat-alert { display:flex; align-items:center; justify-content:space-between; gap:12px; padding:12px 16px; margin-bottom:8px;
  border:1px solid var(--border); border-radius:8px; background:var(--surface); color:var(--ink);
  box-shadow:0 5px 22px #1a2b402b; pointer-events:auto; }
.chat-alert a { color:inherit; font-weight:600; overflow-wrap:anywhere; }
.chat-alert button { flex:none; }
.chat-alert-live { position:absolute; width:1px; height:1px; overflow:hidden; clip-path:inset(50%); }
</style>
