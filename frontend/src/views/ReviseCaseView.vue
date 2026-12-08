<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '../api/http'
import { casesApi, categoryText, newRequestKey } from '../api/cases'
import type { CaseDetail, SourceInput } from '../api/cases'
import SourceEditor from '../components/SourceEditor.vue'
import AmountField from '../components/AmountField.vue'
import VoiceRecorder from '../components/VoiceRecorder.vue'
import { useVoiceInsert } from '../composables/useVoiceInsert'
import type { AmountMode } from '../components/AmountField.vue'

const route = useRoute(), router = useRouter()
const detail = ref<CaseDetail | null>(null), busy = ref(true), saving = ref(false), error = ref('')
const text = ref(''), sources = ref<SourceInput[]>([]), answers = ref<string[]>([])
const textEl = ref<HTMLTextAreaElement | null>(null)
const bodyVoice = ref('')
const bodyVoiceStatus = ref('点击麦克风可把口述转成文字，插入当前光标位置；不会自动提交。')
const { captureSelection, insertAtCursor, replaceSelection } = useVoiceInsert(text, textEl)
const amountMode = ref<AmountMode>('INHERIT'), amount = ref('')
const requestKey = ref(newRequestKey())
const count = computed(() => text.value.length)
const amountOptions = [
  { value: 'INHERIT' as AmountMode, label: '沿用上一版金额' },
  { value: 'CLEAR' as AmountMode, label: '清空为金额未知' },
  { value: 'ZERO' as AmountMode, label: '明确为零元' },
  { value: 'AMOUNT' as AmountMode, label: '填写具体金额' },
]

async function load() {
  busy.value = true; error.value = ''
  try {
    const value = await casesApi.get(String(route.params.id))
    detail.value = value
    text.value = value.text
    sources.value = value.sources.map(source => ({ type: source.type, quote: source.quote }))
    answers.value = value.questions.map(() => '')
    if (value.reportedAmountYuan === null || value.reportedAmountYuan === undefined) amountMode.value = 'INHERIT'
    else if (value.reportedAmountYuan === 0) amountMode.value = 'ZERO'
    else { amountMode.value = 'AMOUNT'; amount.value = String(value.reportedAmountYuan) }
    requestKey.value = newRequestKey()
    await nextTick()
    if (textEl.value) {
      textEl.value.setSelectionRange(text.value.length, text.value.length)
      captureSelection()
    }
  } catch (cause) { error.value = cause instanceof ApiError ? cause.message : '投稿加载失败，请重试' }
  finally { busy.value = false }
}
watch(() => route.params.id, load, { immediate: true })

function onBodyTranscribed(value: string) {
  if (!value.trim()) return
  const field = textEl.value
  if (field && field.selectionStart !== field.selectionEnd) replaceSelection(value)
  else insertAtCursor(value)
  bodyVoiceStatus.value = '转写文字已写入案例正文；选区之外的内容没有改变，可继续编辑或撤销。'
}

function fillUnknown() { answers.value = answers.value.map(() => '未知') }

async function submit() {
  if (!detail.value) return
  error.value = ''
  if (!text.value.trim()) { error.value = '请填写案例正文'; return }
  if (count.value > 16000) { error.value = '案例正文最多 16000 字'; return }
  const cleaned: SourceInput[] = []
  for (const source of sources.value) {
    const quote = source.quote.trim()
    if (!quote) { error.value = '每条来源都需要填写摘录，或删除该条来源'; return }
    const locator = source.locator?.trim()
    cleaned.push({ type: source.type, quote, ...(locator ? { locator } : {}) })
  }
  const trimmedAnswers = answers.value.map(answer => answer.trim())
  if (trimmedAnswers.some(answer => !answer)) { error.value = '请逐条回答问题；不确定可填写“未知”或“跳过”'; return }
  let reportedAmountYuan: number | null | undefined
  if (amountMode.value === 'CLEAR') reportedAmountYuan = null
  if (amountMode.value === 'ZERO') reportedAmountYuan = 0
  if (amountMode.value === 'AMOUNT') {
    if (!/^\d+$/.test(amount.value) || Number(amount.value) > 4294967295) {
      error.value = '请填写 0 到 4294967295 之间的整元金额'; return
    }
    reportedAmountYuan = Number(amount.value)
  }
  saving.value = true
  try {
    const write = await casesApi.revise(detail.value.topicId, {
      baseVersionId: detail.value.versionId, text: text.value, sources: cleaned, answers: trimmedAnswers,
      requestKey: requestKey.value,
      ...(reportedAmountYuan === undefined ? {} : { reportedAmountYuan }),
    })
    await router.push(`/cases/${write.topicId}`)
  } catch (cause) {
    const conflict = cause instanceof ApiError && cause.code === 'VERSION_CONFLICT'
    error.value = conflict
      ? '这条案例已被其他修订更新，请重新加载最新版本后再提交'
      : cause instanceof ApiError ? cause.message : '修订提交失败，请稍后重试；已保留填写内容'
  } finally { saving.value = false }
}
</script>

<template>
  <div class="home-layout case-page" data-testid="revise-case">
    <RouterLink class="back-link" :to="`/cases/${route.params.id}`">← 返回案例详情</RouterLink>
    <p v-if="busy" class="loading-state motion-pending" role="status">正在读取最新版本…</p>
    <section v-else-if="error && !detail" class="load-error" role="alert"><p>{{ error }}</p><button class="button button-primary" @click="load">重新读取</button></section>
    <form v-else-if="detail" class="configuration-section case-form" novalidate @submit.prevent="submit">
      <header class="case-heading"><span class="eyebrow">{{ categoryText(detail.category) }}</span><h1>修订案例</h1>
        <p class="field-help">基于版本 {{ detail.versionId }} 创建新草稿。旧版本及旧检查结果会保留，但不会改变新草稿的可见性。</p>
      </header>
      <div class="case-field-head">
        <label for="revise-text">案例正文</label>
        <VoiceRecorder v-model:text="bodyVoice" compact :show-result="false" :show-message="false" label="修订正文录音转文字" @status="bodyVoiceStatus = $event" @transcribed="onBodyTranscribed" />
      </div>
      <textarea id="revise-text" ref="textEl" v-model="text" rows="12" maxlength="16000" data-testid="revise-text" @select="captureSelection" @keyup="captureSelection" @mouseup="captureSelection" @click="captureSelection" @input="captureSelection"></textarea>
      <p class="field-help">{{ count }} / 16000 字</p>
      <p class="body-voice-status" data-testid="body-voice-status" role="status">{{ bodyVoiceStatus }}</p>
      <SourceEditor v-model="sources" />
      <AmountField v-model:mode="amountMode" v-model:amount="amount" :options="amountOptions" />
      <section v-if="answers.length" class="answers">
        <h2>补充问题回答</h2>
        <p class="field-help">逐条回答本轮问题；不确定可填写“未知”或“跳过”。第五轮后仍可继续改稿，但不会重置追问轮次。</p>
        <button type="button" class="button button-light" data-testid="answers-unknown" @click="fillUnknown">全部填“未知”</button>
        <label v-for="(question, index) in detail.questions" :key="question" class="answer">
          <span>{{ index + 1 }}. {{ question }}</span>
          <textarea v-model="answers[index]" rows="3" maxlength="4000" :data-testid="`answer-${index}`"></textarea>
        </label>
      </section>
      <p v-else class="field-help">当前版本没有待回答的补充问题，本次修订将提交空回答列表。</p>
      <p v-if="error" class="error-message" data-testid="revise-error" role="alert">{{ error }}</p>
      <div class="case-actions">
        <button class="button button-primary" type="submit" data-testid="revise-submit" :disabled="saving" :aria-busy="saving">{{ saving ? '正在提交…' : '提交修订' }}</button>
        <RouterLink class="button button-light" :to="`/cases/${detail.topicId}`">取消</RouterLink>
      </div>
    </form>
  </div>
</template>

<style scoped>
.case-heading { border-top:3px solid var(--navy); background:var(--ice); padding:0 0 10px; margin-bottom:8px; }
.case-heading h1 { margin-bottom:6px; }
.case-form label { margin:15px 0 6px; }
.case-form label > span:first-child { display:block; margin-bottom:4px; font-weight:650; }
.case-field-head { display:flex; align-items:center; justify-content:space-between; gap:8px; margin:15px 0 6px; }
.case-field-head label { margin:0; font-size:14px; font-weight:650; }
.case-form textarea { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:10px 12px; background:#fff; color:var(--ink); font:inherit; line-height:1.6; resize:vertical; }
.body-voice-status { min-height:18px; margin:2px 0 8px; color:var(--muted); font-size:12px; line-height:1.5; }
.answers { border-top:1px solid var(--border); margin-top:18px; padding-top:10px; }
.answers .button { margin-bottom:8px; }
.answer textarea { border:1px solid #b6c8d7; border-radius:4px; }
.case-actions { display:flex; flex-wrap:wrap; gap:10px; margin-top:18px; }
</style>
