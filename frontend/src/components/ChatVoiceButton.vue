<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { newChatUuid } from '../utils/chatUuid'

const props = withDefaults(defineProps<{
  send: (key: string, blob: Blob) => Promise<unknown>; disabled?: boolean; idleLabel?: string
}>(), { idleLabel: '按住说话' })
const emit = defineEmits<{ sent: []; activity: [active: boolean] }>()
const label = ref('')
const recording = ref(false)
const error = ref('')
const uploading = ref(false)
const failed = ref<{ key: string; blob: Blob }>()
let permit = 0
const active = ref(false)
watch(() => active.value || uploading.value, value => emit('activity', value))
let recorder: MediaRecorder | undefined
let stream: MediaStream | undefined
let timer: ReturnType<typeof setInterval> | undefined
let mounted = true

function release() {
  stream?.getTracks().forEach(track => track.stop())
  stream = undefined
  clearInterval(timer)
}

async function upload(file: { key: string; blob: Blob }) {
  uploading.value = true
  error.value = ''
  failed.value = undefined
  try {
    await props.send(file.key, file.blob)
    if (mounted) emit('sent')
  } catch (problem) {
    if (!mounted) return
    error.value = problem instanceof Error ? problem.message : '发送语音失败'
    failed.value = file
  } finally {
    uploading.value = false
  }
}

function finish(send: boolean) {
  if (!active.value) return
  active.value = false
  recording.value = false
  permit++
  clearInterval(timer)
  const current = recorder
  recorder = undefined
  label.value = ''
  if (current?.state === 'recording') {
    if (!send) current.onstop = null
    else uploading.value = true
    current.stop()
  }
  if (!send || !current) release()
}

async function begin() {
  if (props.disabled || uploading.value || active.value || !mounted) return
  failed.value = undefined
  error.value = ''
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    error.value = window.isSecureContext === false
      ? '浏览器要求在安全连接下使用麦克风，当前页面无法录制语音。'
      : '当前浏览器无法录制语音，请使用支持麦克风录制的浏览器。'
    return
  }
  active.value = true
  const token = ++permit
  label.value = '正在准备麦克风'
  try {
    const input = await navigator.mediaDevices.getUserMedia({ audio: true })
    if (token !== permit || !mounted) {
      input.getTracks().forEach(track => track.stop())
      return
    }
    stream = input
    const mimeType = ['audio/webm;codecs=opus', 'audio/mp4', 'audio/ogg;codecs=opus'].find(type => MediaRecorder.isTypeSupported(type))
    if (!mimeType) throw new Error('当前浏览器无法生成支持的语音格式。')
    const current = new MediaRecorder(input, { mimeType, audioBitsPerSecond: 32000 })
    recorder = current
    const chunks: Blob[] = []
    current.ondataavailable = event => { if (event.data.size) chunks.push(event.data) }
    current.onstop = () => {
      input.getTracks().forEach(track => track.stop())
      if (stream === input) stream = undefined
      const blob = new Blob(chunks, { type: mimeType })
      if (mounted && blob.size) void upload({ blob, key: newChatUuid() })
      else uploading.value = false
    }
    current.onerror = () => { finish(false); error.value = '录音中断，请重试。' }
    input.getTracks().forEach(track => { track.onended = () => finish(false) })
    const started = performance.now()
    current.start(250)
    recording.value = true
    label.value = '点击发送'
    timer = setInterval(() => {
      const elapsed = performance.now() - started
      if (elapsed >= 59_800) finish(true)
      else label.value = `点击发送 ${Math.floor(elapsed / 1000)}秒`
    }, 100)
  } catch (problem) {
    if (token !== permit || !mounted) return
    finish(false)
    error.value = problem instanceof DOMException && problem.name === 'NotAllowedError'
      ? '未获得麦克风权限。' : problem instanceof Error ? problem.message : '无法开启麦克风。'
  }
}

function toggle() {
  if (uploading.value) return
  if (active.value) {
    if (recorder) finish(true)
    return
  }
  void begin()
}

function cancel() { finish(false) }
onMounted(() => window.addEventListener('blur', cancel))
onBeforeUnmount(() => {
  if (active.value || uploading.value) emit('activity', false)
  mounted = false
  cancel()
  release()
  window.removeEventListener('blur', cancel)
})
</script>

<template>
  <div class="chat-voice-control">
    <button type="button" class="button button-light hold-voice" :class="{ recording }" :disabled="uploading || disabled"
      :title="active ? '点击发送' : '点击开始录音'" @click="toggle" @keydown.esc.prevent="cancel">{{ uploading ? '正在发送语音…' : (label || idleLabel) }}</button>
    <small v-if="error" role="alert">{{ error }}
      <button v-if="failed" type="button" class="text-button" :disabled="disabled" @click="upload(failed)">重试</button>
    </small>
  </div>
</template>

<style scoped>
.hold-voice { touch-action:none; user-select:none; width:var(--chat-action-w, 88px); min-width:var(--chat-action-w, 88px); height:36px; min-height:36px; padding:2px 4px; font-size:var(--chat-action-font, 14px); line-height:1.15; white-space:normal; text-align:center; overflow-wrap:anywhere; border-radius:8px; }
.hold-voice.recording { color:#842a1d; }
.chat-voice-control { display:flex; flex-direction:column; align-items:flex-start; gap:6px; flex:none; width:var(--chat-action-w, 88px); }
.chat-voice-control > small { max-width:100%; color:#842a1d; font-size:11px; line-height:1.3; overflow-wrap:anywhere; }
.chat-voice-control > small .text-button { display:inline; padding:0 2px; font-size:11px; }
</style>
