<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { chatApi, type Analysis, type AnalysisAction, type Preview, type Selection } from '../api/chat'
import { ApiError } from '../api/http'

const props = defineProps<{ dialogId?: string; messageIds?: string[]; callId?: string; startCall?: boolean }>()
const emit = defineEmits<{ close: []; completed: [] }>()
const mode = ref<'messages' | 'time'>('messages')
const from = ref('')
const to = ref('')
const preview = ref<Preview>()
const current = ref<Analysis>()
const error = ref('')
const busy = ref(false)
let alive = true
let timer: ReturnType<typeof setTimeout> | undefined
const active = computed(() => current.value && ['QUEUED', 'PREPARING', 'RUNNING'].includes(current.value.status))
const labels: Record<Analysis['status'], string> = {
  QUEUED: '已排队', PREPARING: '正在准备来源', NEEDS_DECISION: '部分来源暂不可用',
  RUNNING: '正在分析', COMPLETED: '处理完成，请查看知御官方通告', FAILED: '分析未完成', CANCELED: '已取消',
}

function selection(): Selection {
  if (props.callId) return { sourceType: 'CALL', callId: props.callId }
  if (!props.dialogId) throw new Error('会话已不可用。')
  const base = { sourceType: 'MESSAGES' as const, dialogId: props.dialogId }
  if (mode.value === 'messages' && props.messageIds?.length) return { ...base, messageIds: props.messageIds }
  if (mode.value === 'time' && from.value && to.value && new Date(from.value) < new Date(to.value)) {
    return { ...base, fromAt: new Date(from.value).toISOString(), toAt: new Date(to.value).toISOString() }
  }
  throw new Error('请选择消息，或输入有效的开始与结束时间。')
}

watch(() => [mode.value, from.value, to.value, props.messageIds], () => { preview.value = undefined })

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try { await action() }
  catch (e) { if (alive) error.value = e instanceof Error ? e.message : '处理失败，请重试。' }
  finally { busy.value = false }
}

function update(item: Analysis) {
  if (!alive) return
  clearTimeout(timer)
  current.value = item
  if (item.status === 'COMPLETED') emit('completed')
  if (!active.value) return
  timer = setTimeout(() => void run(async () => update(await chatApi.analysis(item.analysisId))), 1200)
}

function submit() {
  void run(async () => update(await chatApi.analyze(selection())))
}

function decide(action: AnalysisAction) {
  if (!current.value) return
  const previous = current.value
  void run(async () => {
    try { update(await chatApi.analysisAction(previous, action)) }
    catch (e) {
      if (e instanceof ApiError && e.status === 409) update(await chatApi.analysis(previous.analysisId))
      throw e
    }
  })
}

onBeforeUnmount(() => { alive = false; clearTimeout(timer) })
onMounted(() => {
  if (!props.callId) return
  void run(async () => {
    const previous = await chatApi.callAnalysis(props.callId!)
    if (!alive) return
    if (props.startCall && (!previous || previous.status === 'FAILED' || previous.status === 'CANCELED')) {
      update(await chatApi.analyze(selection()))
    } else if (previous) update(previous)
  })
})
</script>

<template>
  <section class="analysis-panel" aria-label="对话分析">
    <header><strong>对话分析</strong><button type="button" class="text-button" @click="emit('close')">关闭</button></header>
    <template v-if="!current && callId">
      <p>按需转写本次通话录音并分析，结果通过知御官方通告反馈。</p>
      <button type="button" class="button" :disabled="busy" @click="submit">{{ busy ? '正在提交…' : '分析本次通话' }}</button>
    </template>
    <template v-else-if="!current">
      <label><input v-model="mode" type="radio" value="messages" /> 多选消息（已选 {{ messageIds?.length || 0 }} 条）</label>
      <label><input v-model="mode" type="radio" value="time" /> 按发送时段</label>
      <div v-if="mode === 'time'" class="analysis-range">
        <label>开始 <input v-model="from" type="datetime-local" /></label>
        <label>结束 <input v-model="to" type="datetime-local" /></label>
      </div>
      <p v-if="preview">共 {{ preview.eligibleMessages }} 条，需要转写 {{ preview.needsTranscription }} 条。
        <span v-if="preview.excludedCalls">已排除 {{ preview.excludedCalls }} 条通话记录。</span>
      </p>
      <div class="analysis-actions">
        <button type="button" class="button button-light" :disabled="busy"
          @click="run(async () => { preview = await chatApi.preview(selection()) })">预览选区</button>
        <button type="button" class="button" :disabled="busy || !preview" @click="submit">提交分析</button>
      </div>
    </template>
    <template v-else>
      <p role="status">{{ labels[current.status] }}</p>
      <p v-if="current.errorCode === 'INPUT_TOO_LONG'">{{ callId ? '本次通话转写超出当前分析长度上限，暂时无法分析。' : '请缩小选区后重试。' }}</p>
      <p v-else-if="current.errorCode === 'MODEL_OUTPUT_INVALID'">未取得可核实的分析结果。</p>
      <p v-else-if="current.errorCode === 'SOURCE_UNAVAILABLE'">授权或来源已失效。</p>
      <p v-if="current.gaps.length">{{ callId ? '本次录音存在未录区间、缺失或转写失败，只能基于可用内容分析。' : `有 ${current.gaps.length} 条语音未取得完整文字。` }}</p>
      <div v-if="current.status === 'NEEDS_DECISION'" class="analysis-actions">
        <button v-if="current.gaps.some(gap => gap.retryable)" type="button" class="button button-light" :disabled="busy"
          @click="decide('RETRY_MISSING')">重试缺失语音</button>
        <button type="button" class="button button-light" :disabled="busy" @click="decide('CONTINUE_PARTIAL')">仅分析可用内容</button>
      </div>
      <button v-if="active || current.status === 'NEEDS_DECISION'" type="button" class="text-button" :disabled="busy"
        @click="decide('CANCEL')">取消分析</button>
      <button v-if="error && active" type="button" class="text-button" :disabled="busy"
        @click="run(async () => { if (current) update(await chatApi.analysis(current.analysisId)) })">刷新进度</button>
    </template>
    <p v-if="error" role="alert">{{ error }}</p>
    <RouterLink v-if="current?.status === 'COMPLETED'" to="/chat?panel=notices">查看知御官方通告</RouterLink>
    <button v-if="callId && (current?.status === 'FAILED' || current?.status === 'CANCELED')" type="button"
      class="text-button" :disabled="busy" @click="submit">重新分析</button>
  </section>
</template>

<style scoped>
.analysis-panel { border-top:1px solid var(--border); background:var(--surface); padding:12px 18px; }
.analysis-panel header { display:flex; align-items:center; justify-content:space-between; }
.analysis-panel > label { display:inline-flex; margin:8px 14px 8px 0; align-items:center; }
.analysis-range,.analysis-actions { display:flex; flex-wrap:wrap; gap:8px 14px; }
.analysis-panel p { margin:8px 0; }
</style>
