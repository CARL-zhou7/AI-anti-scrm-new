<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { chatApi, type CallRecording, type ChatCall, type Evidence } from '../api/chat'
import { apiUrl } from '../api/http'
import { useChatCalls } from '../stores/chatCalls'
import ChatAnalysisPanel from './ChatAnalysisPanel.vue'

const props = defineProps<{ call: ChatCall; startAnalysis?: boolean; evidence?: Evidence }>()
const calls = useChatCalls()
const recording = ref<CallRecording>()
const analyzing = ref(Boolean(props.startAnalysis))
const start = ref(Boolean(props.startAnalysis))
const error = ref('')
const player = ref<HTMLAudioElement>()
let alive = true
let timer: ReturnType<typeof setTimeout> | undefined
const time = (ms: number) => `${Math.floor(ms / 60000)}:${String(Math.floor(ms / 1000) % 60).padStart(2, '0')}`

async function refresh() {
  clearTimeout(timer)
  try {
    const result = await chatApi.callRecording(props.call.callId)
    if (!alive) return
    recording.value = result
    error.value = ''
    if (result.status === 'FINALIZING' || result.status === 'STARTING') timer = setTimeout(() => void refresh(), 2000)
  } catch (problem) { if (alive) error.value = problem instanceof Error ? problem.message : '无法读取通话录音。' }
}

async function play(sliceId: string, mixed = false) {
  const audio = player.value
  if (!audio || calls.active) return
  audio.pause()
  audio.src = apiUrl(`/chat/calls/${props.call.callId}/recording/slices/${sliceId}/audio?mixed=${mixed}`)
  try { await audio.play() }
  catch { if (alive) error.value = '录音播放失败，请重试。' }
}

watch(() => calls.active, active => { if (active) player.value?.pause() })
watch(() => props.call.version, () => { void refresh() })
onMounted(() => {
  void refresh()
  void chatApi.callAnalysis(props.call.callId).then(previous => { if (alive && previous) analyzing.value = true })
    .catch(problem => { if (alive) error.value = problem instanceof Error ? problem.message : '无法读取分析进度。' })
})
onBeforeUnmount(() => { alive = false; clearTimeout(timer); player.value?.pause() })
</script>

<template>
  <div class="call-recording">
    <p v-if="error" role="alert">{{ error }} <button class="text-button" @click="refresh">重试</button></p>
    <template v-if="recording">
      <p v-if="recording.status === 'FINALIZING'">正在整理通话录音。可先提交分析，整理完成后会自动继续。</p>
      <p v-else-if="recording.status === 'FAILED'">本次未取得可用录音。</p>
      <p v-else-if="recording.status === 'EXPIRED'">录音已过期。</p>
      <p v-if="recording.gaps.length">录音只覆盖部分通话，未录区间或缺失内容不会被补写。</p>
      <audio ref="player" controls preload="none" aria-label="通话录音播放器"></audio>
      <ol v-if="recording.slices.length" class="recording-slices">
        <li v-for="slice in recording.slices" :key="slice.sliceId" :class="{ highlighted: evidence?.utteranceId === slice.sliceId }">
          <span>{{ slice.speakerId === call.callerId ? '主叫' : '被叫' }} · {{ time(slice.startMs) }}—{{ time(slice.endMs) }}</span>
          <p v-if="slice.text">{{ slice.text }}</p>
          <div>
            <button class="text-button" :disabled="calls.active" @click="play(slice.sliceId)">单听这段</button>
            <button class="text-button" :disabled="calls.active" @click="play(slice.sliceId, true)">合听同时段</button>
          </div>
        </li>
      </ol>
      <p v-if="recording.slices.some(slice => slice.text)">转写可能有误，请回听对应账号音轨核实。</p>
      <button v-if="!analyzing && ['FINALIZING', 'READY', 'PARTIAL'].includes(recording.status)" class="button"
        @click="start = true; analyzing = true">分析本次通话录音</button>
    </template>
    <ChatAnalysisPanel v-if="analyzing" :call-id="call.callId" :start-call="start" @completed="refresh" @close="analyzing = false" />
  </div>
</template>

<style scoped>
.call-recording { margin-top:10px; }
.call-recording audio { width:100%; }
.recording-slices { max-height:280px; overflow:auto; padding-left:22px; }
.recording-slices li { padding:8px 4px; border-bottom:1px solid var(--border); }
.recording-slices li p { white-space:pre-wrap; overflow-wrap:anywhere; }
.recording-slices .highlighted { background:#fff1ca; }
</style>
