<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError, http } from '../api/http'

type Phase = 'idle' | 'requesting' | 'recording' | 'uploading' | 'transcribing'
interface Transcript {
  transcriptId: string
  status: 'PENDING' | 'READY' | 'FAILED' | 'EXPIRED'
  expiresAt: string
  text?: string | null
  errorCode?: string | null
}

const props = withDefaults(defineProps<{
  label?: string
  purpose?: 'SUBMISSION' | 'REVERSE' | 'DISCUSSION' | 'CHAT'
  maxSeconds?: number
  compact?: boolean
  showResult?: boolean
  showMessage?: boolean
  disabled?: boolean
}>(), {
  label: '录音转文字',
  purpose: 'SUBMISSION',
  maxSeconds: 300,
  compact: false,
  showResult: true,
  showMessage: true,
})

const maxDuration = computed(() => Math.max(10, Math.min(props.maxSeconds, 300)))
const durationLabel = computed(() => maxDuration.value === 300 ? '5 分钟' : `${maxDuration.value} 秒`)
const helpText = computed(() => `录音只保存在私有存储，仅本人可用；最长 ${durationLabel.value}、不超过 10 MiB，转写草稿 24 小时有效。转写只写入可编辑文本，不会自动发送或提交。`)
const composerDictation = computed(() => props.purpose === 'DISCUSSION' || props.purpose === 'CHAT')

const text = defineModel<string>('text', { default: '' })
const emit = defineEmits<{
  transcribed: [text: string]
  accepted: [text: string, transcriptId: string]
  status: [message: string]
  activity: [active: boolean]
  recording: []
}>()

const phase = ref<Phase>('idle')
const message = ref('')
const elapsed = ref(0)
const isBusy = computed(() => phase.value === 'uploading' || phase.value === 'transcribing')
const isRecording = computed(() => phase.value === 'recording')
const canStart = computed(() => phase.value === 'idle' && !isBusy.value)

watch(message, value => emit('status', value))
watch(phase, value => {
  emit('activity', value !== 'idle')
  if (value === 'recording') emit('recording')
})

const MAX_BYTES = 10 * 1024 * 1024
const MAX_MILLIS = computed(() => maxDuration.value * 1000)

let recorder: MediaRecorder | null = null
let stream: MediaStream | null = null
let chunks: Blob[] = []
let startedAt = 0
let tick: number | undefined
let poll: number | undefined
let attempt = 0

function start() {
  if (!canStart.value || props.disabled) return
  message.value = ''
  elapsed.value = 0
  chunks = []
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    fail('当前浏览器不支持录音，请继续使用文字输入。')
    return
  }
  phase.value = 'requesting'
  message.value = '请允许麦克风权限以开始录音。'
  void requestMicrophone(++attempt)
}

async function requestMicrophone(recordingAttempt: number) {
  try {
    const input = await navigator.mediaDevices.getUserMedia({ audio: true })
    if (recordingAttempt !== attempt) {
      input.getTracks().forEach(track => track.stop())
      return
    }
    stream = input
    const mimeType = pickMime()
    recorder = mimeType ? new MediaRecorder(stream, { mimeType }) : new MediaRecorder(stream)
    recorder.ondataavailable = event => {
      if (recordingAttempt === attempt && event.data && event.data.size > 0) chunks.push(event.data)
    }
    recorder.onstop = () => { void finish(recordingAttempt) }
    recorder.onerror = () => {
      if (recordingAttempt === attempt) fail('录音失败，请检查麦克风后重试；原有文字没有改变。')
    }
    startedAt = Date.now()
    recorder.start(500)
    phase.value = 'recording'
    message.value = `正在录音。最多 ${durationLabel.value}；停止后会自动上传并转写。`
    tick = window.setInterval(() => {
      elapsed.value = Math.floor((Date.now() - startedAt) / 1000)
      if (Date.now() - startedAt >= MAX_MILLIS.value) {
        stop()
      }
    }, 500)
  } catch (cause) {
    if (recordingAttempt === attempt) fail(microphoneMessage(cause))
  }
}

function stop() {
  if (phase.value !== 'recording') return
  clearTick()
  phase.value = 'uploading'
  message.value = '正在上传录音并转写…'
  try {
    recorder?.stop()
  } catch {
    fail('录音停止失败，请重试；原有文字没有改变。')
  }
  stopTracks()
}

function cancel() {
  attempt++
  clearTick()
  clearPoll()
  if (recorder && phase.value === 'recording') {
    try { recorder.stop() } catch { /* already stopped */ }
  }
  stopTracks()
  phase.value = 'idle'
  message.value = '已取消录音，原有文字没有改变。'
}

function cancelWait() {
  attempt++
  clearPoll()
  phase.value = 'idle'
  message.value = '已取消等待转写，原有文字没有改变。'
}

function clearTranscript() {
  text.value = ''
  message.value = '已清除转写文字，原有正文没有改变。'
}

async function finish(recordingAttempt: number) {
  if (recordingAttempt !== attempt) return
  const blob = new Blob(chunks, { type: recorder?.mimeType || 'audio/webm' })
  chunks = []
  if (blob.size === 0) {
    fail('没有录到声音，请检查麦克风后重试；原有文字没有改变。')
    return
  }
  if (blob.size > MAX_BYTES) {
    fail('录音超过 10 MiB 上限，请缩短录音；原有文字没有改变。')
    return
  }
  if (Date.now() - startedAt > MAX_MILLIS.value + 2000) {
    fail(`录音超过 ${durationLabel.value}上限，请缩短录音；原有文字没有改变。`)
    return
  }
  const form = new FormData()
  form.append('audio', blob, `recording.${extension(blob.type)}`)
  form.append('purpose', props.purpose)
  form.append('requestKey', newRequestKey())
  phase.value = 'uploading'
  try {
    const created = await http.postForm<Transcript>('/voice-transcripts', form)
    if (recordingAttempt !== attempt) return
    if (created.status === 'READY') {
      accept(created.text, created.transcriptId)
      return
    }
    if (created.status === 'FAILED' || created.status === 'EXPIRED') {
      fail(transcriptError(created.errorCode, created.status))
      return
    }
    phase.value = 'transcribing'
    message.value = '录音已上传，正在等待转写结果…'
    schedulePoll(created.transcriptId, Date.now() + 120_000, recordingAttempt)
  } catch (cause) {
    if (recordingAttempt === attempt)
      fail(cause instanceof ApiError ? uploadError(cause) : '录音上传失败，请稍后重试；原有文字没有改变。')
  }
}

function schedulePoll(transcriptId: string, deadline: number, recordingAttempt: number) {
  poll = window.setTimeout(() => { void pollTranscript(transcriptId, deadline, recordingAttempt) }, 1000)
}

async function pollTranscript(transcriptId: string, deadline: number, recordingAttempt: number) {
  if (recordingAttempt !== attempt) return
  try {
    const result = await http.get<Transcript>(`/voice-transcripts/${encodeURIComponent(transcriptId)}`)
    if (recordingAttempt !== attempt) return
    if (result.status === 'READY') {
      accept(result.text, result.transcriptId)
      return
    }
    if (result.status === 'FAILED' || result.status === 'EXPIRED') {
      fail(transcriptError(result.errorCode, result.status))
      return
    }
    if (Date.now() >= deadline) {
      fail('转写等待超时，请稍后重试或继续使用文字输入；原有文字没有改变。')
      return
    }
    schedulePoll(transcriptId, deadline, recordingAttempt)
  } catch (cause) {
    if (recordingAttempt !== attempt) return
    if (cause instanceof ApiError && cause.status === 409) {
      fail('语音转写草稿已过期，请重新录制或继续使用文字输入；原有文字没有改变。')
      return
    }
    if (Date.now() >= deadline) {
      fail('转写等待超时，请稍后重试或继续使用文字输入；原有文字没有改变。')
      return
    }
    schedulePoll(transcriptId, deadline, recordingAttempt)
  }
}

function accept(value: string | null | undefined, transcriptId: string) {
  const transcript = (value || '').trim()
  if (!transcript) {
    fail('没有识别到清晰语音，请重录或继续使用文字输入；原有文字没有改变。')
    return
  }
  text.value = transcript
  phase.value = 'idle'
  message.value = '转写完成。请逐字核对；可编辑后再使用，原有内容没有被自动提交。'
  emit('transcribed', transcript)
  emit('accepted', transcript, transcriptId)
}

function fail(reason: string) {
  attempt++
  clearTick()
  clearPoll()
  stopTracks()
  phase.value = 'idle'
  message.value = reason
}

function microphoneMessage(cause: unknown) {
  if (cause instanceof DOMException && (cause.name === 'NotAllowedError' || cause.name === 'SecurityError')) {
    return '麦克风权限被拒绝，请允许后重试；你仍可以继续使用文字输入。'
  }
  if (cause instanceof DOMException && cause.name === 'NotFoundError') {
    return '没有找到麦克风，请检查设备；你仍可以继续使用文字输入。'
  }
  return '无法启动录音，请检查麦克风权限；你仍可以继续使用文字输入。'
}

function uploadError(cause: ApiError) {
  if (cause.status === 413 || cause.code === 'FILE_TOO_LARGE') return '录音超过 10 MiB 上限，请缩短录音；原有文字没有改变。'
  if (cause.status === 415) return '当前录音格式不受支持，请换用浏览器或继续使用文字输入。'
  return transcriptError(cause.code, 'FAILED')
}

function transcriptError(code: string | null | undefined, status: string) {
  if (status === 'EXPIRED' || code === 'RESOURCE_EXPIRED') {
    return '语音转写草稿已过期，请重新录制或继续使用文字输入；原有文字没有改变。'
  }
  switch (code) {
    case 'ASR_NOT_CONFIGURED':
      return '语音转写服务尚未配置，请继续使用文字输入；原有文字没有改变。'
    case 'ASR_UNAUTHORIZED':
      return '语音转写服务授权失败，请联系管理员；你仍可以继续使用文字输入。'
    case 'ASR_EMPTY':
      return '没有识别到清晰语音，请重录或继续使用文字输入；原有文字没有改变。'
    case 'ASR_TIMEOUT':
    case 'ASR_NETWORK':
      return '语音转写暂时超时或网络失败，请稍后重试；原有文字没有改变。'
    default:
      return '语音转写失败，请稍后重试或继续使用文字输入；原有文字没有改变。'
  }
}

function pickMime() {
  const candidates = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4', 'audio/mpeg']
  if (typeof MediaRecorder.isTypeSupported !== 'function') return ''
  return candidates.find(type => MediaRecorder.isTypeSupported(type)) || ''
}

function extension(mime: string) {
  const value = (mime || '').toLowerCase()
  if (value.includes('mp4')) return 'm4a'
  if (value.includes('mpeg') || value.includes('mp3')) return 'mp3'
  if (value.includes('wav')) return 'wav'
  return 'webm'
}

function newRequestKey() {
  return crypto.randomUUID()
}

function clearTick() {
  if (tick !== undefined) window.clearInterval(tick)
  tick = undefined
}

function clearPoll() {
  if (poll !== undefined) window.clearTimeout(poll)
  poll = undefined
}

function stopTracks() {
  stream?.getTracks().forEach(track => track.stop())
  stream = null
}

function clock(value: number) {
  return `${String(Math.floor(value / 60)).padStart(2, '0')}:${String(value % 60).padStart(2, '0')}`
}

onBeforeUnmount(() => {
  if (phase.value !== 'idle') emit('activity', false)
  attempt++
  clearTick()
  clearPoll()
  if (recorder && phase.value === 'recording') {
    try { recorder.stop() } catch { /* already stopped */ }
  }
  stopTracks()
})
</script>

<template>
  <section :class="['voice-recorder', { 'voice-recorder-compact': compact }]" data-testid="voice-recorder">
    <template v-if="!compact">
      <div class="voice-head">
        <strong>{{ label }}</strong>
        <span v-if="isRecording" class="voice-clock" data-testid="voice-clock">{{ clock(elapsed) }} / {{ clock(maxDuration) }}</span>
        <span v-else-if="isBusy" class="voice-clock">处理中…</span>
      </div>
      <p class="field-help">{{ helpText }}</p>
    </template>
    <div class="voice-actions">
      <button v-if="canStart" type="button"
        :class="compact ? 'voice-mic-button' : 'button button-light'"
        data-testid="voice-start"
        :aria-label="compact ? (composerDictation ? label : '开始录音') : undefined"
        :data-tooltip="compact ? helpText : undefined"
        :disabled="disabled"
        @click="start">
        <svg v-if="compact" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor"
          stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <rect x="9" y="3" width="6" height="11" rx="3"></rect>
          <path d="M5 11a7 7 0 0 0 14 0M12 18v3M9 21h6"></path>
        </svg>
        <template v-else>开始录音</template>
      </button>
      <button v-if="isRecording" type="button"
        :class="compact ? 'button button-primary compact-action' : 'button button-primary'"
        data-testid="voice-stop" @click="stop">停止并转写</button>
      <button v-if="phase === 'requesting' || isRecording" type="button"
        :class="compact ? 'button button-light compact-action' : 'button button-light'"
        data-testid="voice-cancel" @click="cancel">取消录音</button>
      <button v-if="isBusy" type="button"
        :class="compact ? 'button button-light compact-action' : 'button button-light'"
        data-testid="voice-cancel-wait" @click="cancelWait">取消等待</button>
      <span v-if="compact && isRecording" class="voice-clock" data-testid="voice-clock">{{ clock(elapsed) }} / {{ clock(maxDuration) }}</span>
      <span v-else-if="compact && isBusy" class="voice-clock">处理中…</span>
    </div>
    <p v-if="message && showMessage" :class="['field-help', 'voice-message', { 'voice-message-compact': compact }]" data-testid="voice-message" role="status">{{ message }}</p>
    <div v-if="text && showResult" class="voice-result">
      <label>
        <span>转写结果（可编辑）</span>
        <textarea v-model="text" rows="3" data-testid="voice-text" aria-label="转写结果，可编辑"></textarea>
      </label>
      <button type="button" class="button button-light" data-testid="voice-clear" @click="clearTranscript">清除转写文字</button>
    </div>
  </section>
</template>

<style scoped>
.voice-recorder { border:1px dashed #a9bdcc; border-radius:4px; padding:10px 12px; margin:10px 0 4px; background:#f8fbfd; }
.voice-head { display:flex; justify-content:space-between; align-items:center; gap:8px; color:var(--ink); font-size:14px; }
.voice-clock { color:#8a4b2a; font-variant-numeric:tabular-nums; font-size:12px; }
.voice-actions { display:flex; flex-wrap:wrap; align-items:center; gap:8px; margin-top:4px; }
.voice-message { margin:6px 0 0; }
.voice-result { margin-top:4px; }
.voice-result label { margin:8px 0 4px; }
.voice-result label span { display:block; margin-bottom:4px; font-size:13px; font-weight:650; }
.voice-result textarea { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:8px 10px; background:#fff; color:var(--ink); font:inherit; font-size:14px; line-height:1.55; resize:vertical; }
.voice-recorder-compact { display:inline-flex; flex-direction:column; align-items:flex-end; gap:2px; position:relative; border:0; background:none; padding:0; margin:0; }
.voice-recorder-compact .voice-actions { flex-wrap:nowrap; gap:5px; margin:0; }
.voice-recorder-compact .compact-action { font-size:11px; padding:5px 8px; }
.voice-recorder-compact .voice-message { max-width:280px; margin:2px 0 0; text-align:right; font-size:11px; line-height:1.45; }
.voice-mic-button { position:relative; display:inline-flex; align-items:center; justify-content:center; width:36px; height:36px; padding:0; border:1px solid #b6c8d7; border-radius:50%; background:#fff; color:var(--navy); cursor:pointer; }
.voice-mic-button:hover { background:#eef4f8; }
.voice-mic-button:disabled { cursor:default; opacity:.6; }
.voice-mic-button:focus-visible { outline:2px solid #1f5f80; outline-offset:2px; }
.voice-mic-button::after { content:attr(data-tooltip); position:absolute; right:0; bottom:calc(100% + 9px); z-index:30; width:280px; padding:8px 10px; border-radius:4px; background:#102a3a; color:#fff; box-shadow:0 4px 14px rgba(16,42,58,.2); font-size:12px; font-weight:400; line-height:1.5; text-align:left; white-space:normal; opacity:0; visibility:hidden; transform:translateY(4px); transition:opacity .15s, transform .15s, visibility .15s; pointer-events:none; }
.voice-mic-button:hover::after, .voice-mic-button:focus-visible::after { opacity:1; visibility:visible; transform:none; }
</style>
