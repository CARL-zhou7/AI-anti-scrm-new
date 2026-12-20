<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { chatApi, type Transcript } from '../api/chat'
import { ApiError } from '../api/http'

const props = defineProps<{ messageId: string; available: boolean; own: boolean }>()
const item = ref<Transcript>()
const error = ref<{ message: string; retryable: boolean }>()
const loading = ref(false)
let alive = true
let timer: ReturnType<typeof setTimeout> | undefined

async function request(retry = false, existing?: string) {
  if (!props.available || loading.value) return
  loading.value = true
  error.value = undefined
  try {
    const result = existing ? await chatApi.transcript(existing) : await chatApi.transcribe(props.messageId, retry)
    if (!alive) return
    item.value = result
    if (result.status === 'QUEUED' || result.status === 'RUNNING') {
      timer = setTimeout(() => void request(false, result.transcriptId), 1200)
    }
  } catch (problem) {
    if (!alive) return
    const status = problem instanceof ApiError ? problem.status : 0
    error.value = { message: problem instanceof Error ? problem.message : '暂时无法转文字。',
      retryable: status === 0 || status === 429 || status >= 500 }
  } finally {
    if (alive) loading.value = false
  }
}

onMounted(() => { void request() })
onBeforeUnmount(() => { alive = false; clearTimeout(timer) })
</script>

<template>
  <div class="chat-transcript" :class="{ 'chat-transcript-own': own }" role="status">
    <p v-if="!available">当前环境尚未启用语音转文字。</p>
    <p v-else-if="error">{{ error.message }}
      <button v-if="error.retryable" type="button" class="text-button" @click="request(false, item?.transcriptId)">重试</button>
    </p>
    <p v-else-if="loading || !item || item.status === 'QUEUED' || item.status === 'RUNNING'">正在转文字…</p>
    <template v-else-if="item.status === 'READY' || item.status === 'PARTIAL'">
      <p v-for="line in item.utterances" :key="line.utteranceId">{{ line.text }}</p>
      <p v-if="!item.utterances.length">这条语音没有识别到文字。</p>
      <small v-else-if="item.status === 'PARTIAL'">有部分语音未能识别。</small>
    </template>
    <p v-else-if="item.status === 'FAILED'">
      {{ item.gaps.some(gap => gap.reason === 'ASR_EMPTY') ? '这条语音没有识别到文字。' : '暂时无法转文字。' }}
      <button type="button" class="text-button" @click="request(true)">重试</button>
    </p>
    <p v-else>该转写已不可用。</p>
  </div>
</template>

<style scoped>
.chat-transcript { box-sizing:border-box; width:fit-content; max-width:min(100%, 34rem); margin:4px auto 0 0; padding:8px 12px;
  border-radius:8px; background:#edf2f5; font-size:14px; line-height:1.55; text-align:left; overflow-wrap:anywhere; }
.chat-transcript-own { margin-inline: auto 0; background:#e8f1ed; }
.chat-transcript p { margin:0; white-space:pre-wrap; }
.chat-transcript p + p { margin-top:4px; }
</style>
