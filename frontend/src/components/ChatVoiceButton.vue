<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { chatApi } from '../api/chat'

const props = defineProps<{ dialogId: string }>()
const emit = defineEmits<{ sent: [] }>()
const label = ref('按住说话')
const error = ref('')
const uploading = ref(false)
const failed = ref<{ key: string; blob: Blob }>()
let pointer: number | undefined
let initialY = 0
let cancelled = false
let permit = 0
let active = false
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
    await chatApi.sendVoice(props.dialogId, file.key, file.blob)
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
  if (!active) return
  active = false
  pointer = undefined
  permit++
  clearInterval(timer)
  const current = recorder
  recorder = undefined
  label.value = '按住说话'
  if (current?.state === 'recording') {
    if (!send) current.onstop = null
    else uploading.value = true
    current.stop()
  }
  if (!send || !current) release()
}

async function begin() {
  if (uploading.value || active || !mounted) return
  failed.value = undefined
  error.value = ''
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    error.value = '当前浏览器无法录制语音，请使用支持麦克风录制的浏览器。'
    return
  }
  active = true
  cancelled = false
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
      if (mounted && blob.size) void upload({ blob, key: crypto.randomUUID() })
      else uploading.value = false
    }
    current.onerror = () => { finish(false); error.value = '录音中断，请重试。' }
    input.getTracks().forEach(track => { track.onended = () => finish(false) })
    const started = performance.now()
    current.start(250)
    label.value = '松开发送 · 上滑取消'
    timer = setInterval(() => {
      const elapsed = performance.now() - started
      if (elapsed >= 59_800) finish(!cancelled)
      else label.value = cancelled ? '松开取消' : `${Math.floor(elapsed / 1000)} 秒 · 上滑取消`
    }, 100)
  } catch (problem) {
    if (token !== permit || !mounted) return
    finish(false)
    error.value = problem instanceof DOMException && problem.name === 'NotAllowedError'
      ? '未获得麦克风权限。' : problem instanceof Error ? problem.message : '无法开启麦克风。'
  }
}

function down(event: PointerEvent) {
  if (event.button !== 0 || active || uploading.value) return
  event.preventDefault()
  pointer = event.pointerId
  initialY = event.clientY
  const button = event.currentTarget as HTMLButtonElement
  button.focus()
  button.setPointerCapture(event.pointerId)
  void begin()
}

function move(event: PointerEvent) {
  if (!active || event.pointerId !== pointer) return
  cancelled = initialY - event.clientY >= 48
  label.value = cancelled ? '松开取消' : '松开发送 · 上滑取消'
}

function up(event: PointerEvent) {
  if (event.pointerId === pointer) finish(event.type === 'pointerup' && initialY - event.clientY < 48)
}

function keyboard(event: KeyboardEvent) {
  if (event.key !== ' ' && event.key !== 'Enter') return
  event.preventDefault()
  if (event.type === 'keyup') finish(!cancelled)
  else if (!event.repeat) void begin()
}

function cancel() { finish(false) }
onMounted(() => window.addEventListener('blur', cancel))
onBeforeUnmount(() => {
  mounted = false
  cancel()
  release()
  window.removeEventListener('blur', cancel)
})
</script>

<template>
  <div class="chat-voice-control">
    <button type="button" class="button button-light hold-voice" :disabled="uploading"
      @pointerdown="down" @pointermove="move" @pointerup="up" @pointercancel="up" @lostpointercapture="up"
      @keydown="keyboard" @keyup="keyboard" @keydown.esc.prevent="cancel">{{ uploading ? '正在发送语音…' : label }}</button>
    <small v-if="error" role="alert">{{ error }}
      <button v-if="failed" type="button" class="text-button" @click="upload(failed)">重试</button>
    </small>
  </div>
</template>

<style scoped>
.hold-voice { touch-action:none; user-select:none; white-space:nowrap; }
.chat-voice-control { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
</style>
