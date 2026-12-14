<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '../api/http'
import { casesApi, categoryText, newRequestKey } from '../api/cases'
import type { CaseDetail, RevisionAssistQuestion, SourceInput } from '../api/cases'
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

// Guided assistant: one question per material gap, collected in the chat pane, one suggestion at the end.
interface AssistMessage { id: number; role: 'assistant' | 'user'; text: string }
const assistQuestions = ref<RevisionAssistQuestion[]>([])
const assistAnswers = ref<string[]>([])
const assistStep = ref(0)
const assistInput = ref('')
const assistMessages = ref<AssistMessage[]>([])
const assistLoading = ref(false), assistBusy = ref(false), assistDone = ref(false)
const assistError = ref('')
const assistNote = ref('')
const suggestionSummary = ref('')
const suggestionUndo = ref<{ text: string; answers: string[] } | null>(null)
const manualFallback = ref(false)
// No-gap start keeps the chat input usable: the volunteer can dictate a free-form revision request.
const assistNoQuestions = ref(false)
const assistVoice = ref('')
const messagesEl = ref<HTMLElement | null>(null)
let nextMessageId = 1

const allAnswered = computed(() => assistQuestions.value.length > 0
  && assistAnswers.value.length === assistQuestions.value.length
  && assistAnswers.value.every(answer => Boolean(answer.trim())))

function pushMessage(role: AssistMessage['role'], text: string) {
  assistMessages.value.push({ id: nextMessageId++, role, text })
  void nextTick(() => { if (messagesEl.value) messagesEl.value.scrollTop = messagesEl.value.scrollHeight })
}

async function startAssist() {
  if (!detail.value) return
  assistLoading.value = true; assistError.value = ''; assistDone.value = false
  assistMessages.value = []; assistQuestions.value = []; assistAnswers.value = []
  assistStep.value = 0; assistInput.value = ''; assistNote.value = ''; suggestionSummary.value = ''
  suggestionUndo.value = null; manualFallback.value = false
  assistNoQuestions.value = false; assistVoice.value = ''
  nextMessageId = 1
  try {
    const start = await casesApi.revisionAssist(detail.value.topicId, detail.value.versionId)
    assistNote.value = start.note
    assistQuestions.value = start.questions
    pushMessage('assistant', start.note)
    if (!start.questions.length) {
      assistDone.value = true
      assistNoQuestions.value = true
      return
    }
    pushMessage('assistant', start.questions[0].text)
  } catch (cause) {
    assistError.value = cause instanceof ApiError
      ? `${cause.message}；可在左侧直接改稿，并在下方手动回答问题`
      : 'AI 助手暂时不可用；可在左侧直接改稿，并在下方手动回答问题'
    manualFallback.value = true
  } finally { assistLoading.value = false }
}

async function submitAssistAnswer() {
  const answer = assistInput.value.trim()
  if (!answer || assistBusy.value || assistDone.value) return
  if (answer.length > 4000) { assistError.value = '每条回答最多 4000 字'; return }
  const question = assistQuestions.value[assistStep.value]
  if (!question) return
  assistError.value = ''
  pushMessage('user', answer)
  assistAnswers.value[assistStep.value] = answer
  if (question.formalIndex >= 0) answers.value[question.formalIndex] = answer
  assistInput.value = ''
  if (assistStep.value + 1 < assistQuestions.value.length) {
    assistStep.value += 1
    pushMessage('assistant', `已记录。${assistQuestions.value[assistStep.value].text}`)
    return
  }
  await generateSuggestion()
}

async function generateSuggestion() {
  if (!detail.value || assistBusy.value) return
  if (!allAnswered.value) { assistError.value = '请先回答全部问题'; return }
  assistBusy.value = true; assistError.value = ''
  try {
    const result = await casesApi.revisionSuggest(detail.value.topicId, {
      baseVersionId: detail.value.versionId,
      answers: assistQuestions.value.map((question, index) => ({
        question: question.text, answer: assistAnswers.value[index] ?? '',
      })),
    })
    suggestionUndo.value = { text: text.value, answers: [...answers.value] }
    text.value = result.text
    suggestionSummary.value = result.summary
    assistDone.value = true
    pushMessage('assistant', `${result.summary} 修订建议已一次性填入左侧正文，请核对后提交；不会自动提交或覆盖已审核版本。`)
  } catch (cause) {
    assistError.value = cause instanceof ApiError
      ? cause.message
      : '生成修订建议失败，请重试；左侧正文未被修改'
  } finally { assistBusy.value = false }
}

function onAssistTranscribed(value: string) {
  const transcript = value.trim()
  if (!transcript) return
  assistInput.value = assistInput.value.trim() ? `${assistInput.value.trim()} ${transcript}` : transcript
  assistError.value = ''
}

// With no material gaps there is nothing to answer, so the free-form note is sent as one round of guidance.
async function submitFreeForm() {
  if (!detail.value || assistBusy.value) return
  const note = assistInput.value.trim()
  if (!note) return
  if (note.length > 4000) { assistError.value = '每条说明最多 4000 字'; return }
  assistError.value = ''
  pushMessage('user', note)
  assistBusy.value = true
  try {
    const result = await casesApi.revisionSuggest(detail.value.topicId, {
      baseVersionId: detail.value.versionId,
      answers: [{ question: '志愿者希望如何修订', answer: note }],
    })
    suggestionUndo.value = { text: text.value, answers: [...answers.value] }
    text.value = result.text
    suggestionSummary.value = result.summary
    assistDone.value = true
    assistNoQuestions.value = false
    assistInput.value = ''
    assistVoice.value = ''
    pushMessage('assistant', `${result.summary} 修订建议已一次性填入左侧正文，请核对后提交；不会自动提交或覆盖已审核版本。`)
  } catch (cause) {
    assistError.value = cause instanceof ApiError
      ? cause.message
      : '生成修订建议失败，请重试；左侧正文未被修改'
  } finally { assistBusy.value = false }
}

function submitAssistInput() {
  if (assistQuestions.value.length > 0) void submitAssistAnswer()
  else void submitFreeForm()
}

function undoFill() {
  if (!suggestionUndo.value) return
  text.value = suggestionUndo.value.text
  answers.value = [...suggestionUndo.value.answers]
  suggestionUndo.value = null
  suggestionSummary.value = ''
  assistDone.value = true
  pushMessage('assistant', '已撤销本次填入，左侧恢复为填入前的内容。')
}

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
    await startAssist()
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
  if (trimmedAnswers.some(answer => !answer)) {
    error.value = '请先在右侧助手逐个回答问题；不确定可填写“未知”或“跳过”'
    return
  }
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
    await router.push({ path: `/cases/${write.topicId}`, query: { submitted: write.versionId } })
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
    <div v-else-if="detail" class="revise-workspace">
      <form class="configuration-section case-form" novalidate @submit.prevent="submit">
        <header class="case-heading"><span class="eyebrow">修订案例 · 基于版本 {{ detail.versionId }}</span><h1 data-testid="revise-title">{{ detail.category }}</h1>
          <p class="field-help">右侧助手按材料缺口逐个追问，收集完后一次性把建议填到左侧正文。旧版本及旧检查结果会保留，新草稿的可见性仍由重新审核决定。</p>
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
        <section v-if="manualFallback && detail.questions.length" class="answers">
          <h2>补充问题回答</h2>
          <p class="field-help">AI 助手不可用时，仍可在这里逐条回答；不确定可填写“未知”或“跳过”。第五轮后仍可继续改稿，但不会重置追问轮次。</p>
          <button type="button" class="button button-light" data-testid="answers-unknown" @click="fillUnknown">全部填“未知”</button>
          <label v-for="(question, index) in detail.questions" :key="question" class="answer">
            <span>{{ index + 1 }}. {{ question }}</span>
            <textarea v-model="answers[index]" rows="3" maxlength="4000" :data-testid="`answer-${index}`"></textarea>
          </label>
        </section>
        <p v-if="error" class="error-message" data-testid="revise-error" role="alert">{{ error }}</p>
        <div class="case-actions">
          <button class="button button-primary" type="submit" data-testid="revise-submit" :disabled="saving" :aria-busy="saving">{{ saving ? '正在提交…' : '提交修订' }}</button>
          <RouterLink class="button button-light" :to="`/cases/${detail.topicId}`">取消</RouterLink>
        </div>
      </form>

      <aside class="assistant-panel" data-testid="revision-assistant" aria-label="AI 修订助手">
        <header class="assistant-heading">
          <div><span class="eyebrow">AI 修订助手</span><h2>按材料缺口逐个问</h2></div>
          <span class="assistant-badge">试用</span>
        </header>
        <p class="assistant-intro">问题会根据当前版本缺少的材料自动生成；回答只用于本轮建议，不会立刻改动左侧，也不会自动提交或覆盖已审核版本。</p>
        <p v-if="assistLoading" class="loading-state motion-pending" data-testid="assist-loading" role="status">正在准备问题…</p>
        <div v-else ref="messagesEl" class="assistant-messages" aria-live="polite" data-testid="assist-messages">
          <div v-for="message in assistMessages" :key="message.id" :class="['assistant-message', message.role]">
            <span class="assistant-role">{{ message.role === 'user' ? '你' : 'AI 助手' }}</span>
            <p>{{ message.text }}</p>
          </div>
        </div>
        <p v-if="assistError" class="error-message assistant-error" data-testid="assist-error" role="alert">{{ assistError }}</p>
        <p v-if="suggestionSummary" class="assistant-filled" data-testid="assist-filled">已填入左侧正文：{{ suggestionSummary }}<button v-if="suggestionUndo" type="button" class="assistant-undo" data-testid="assist-undo" @click="undoFill">撤销本次填入</button></p>
        <p v-if="assistDone && !suggestionSummary && !assistError" class="assistant-note" data-testid="assist-manual">没有必须追问的材料缺口；可直接在左侧改稿，也可以告诉助手想怎么改。</p>
        <div v-if="assistDone && assistError && allAnswered" class="assist-retry">
          <button type="button" class="button button-light" data-testid="assist-retry" :disabled="assistBusy" @click="generateSuggestion">{{ assistBusy ? '生成中…' : '重新生成修订建议' }}</button>
        </div>
        <form v-if="!assistLoading && (!assistDone || assistNoQuestions)" class="assistant-compose" data-testid="assist-form" @submit.prevent="submitAssistInput">
          <textarea v-model="assistInput" rows="3" maxlength="4000" data-testid="assist-input" :placeholder="assistQuestions.length ? '回答这个问题；不确定可以写“未知”或“跳过”' : '可直接告诉助手想怎么改，或在左侧手动编辑'" @keydown.enter.exact.prevent="submitAssistInput"></textarea>
          <div class="assistant-compose-footer">
            <span class="assistant-compose-hint">{{ assistInput.length }} / 4000 字 · Enter 发送</span>
            <div class="assistant-actions">
              <VoiceRecorder v-model:text="assistVoice" compact :show-result="false" label="助手录音转文字" @transcribed="onAssistTranscribed" />
              <button class="button button-primary" type="submit" data-testid="assist-send" :disabled="assistBusy || !assistInput.trim()" :aria-busy="assistBusy">{{ assistBusy ? '整理中…' : (assistQuestions.length ? '发送回答' : '发送说明') }}</button>
            </div>
          </div>
        </form>
        <p class="assistant-disclaimer">AI 可能遗漏或整理错误；建议会填入左侧供你修改，提交前请逐项核对。</p>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.case-heading { border-top:3px solid var(--navy); background:var(--ice); padding:0 0 10px; margin-bottom:8px; }
.case-heading h1 { margin-bottom:6px; overflow-wrap:anywhere; }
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
.revise-workspace { display:grid; grid-template-columns:minmax(0,1.35fr) minmax(300px,.85fr); gap:18px; align-items:start; }
.case-form { max-width:none; min-width:0; }
.assistant-panel { position:sticky; top:18px; display:flex; flex-direction:column; max-height:calc(100vh - 120px); border:1px solid var(--border); border-radius:4px; background:#fff; padding:16px; min-width:0; }
.assistant-heading { display:flex; align-items:flex-start; justify-content:space-between; gap:10px; }
.assistant-heading h2 { margin:4px 0 0; font-size:20px; }
.assistant-badge { flex:none; border:1px solid #c79a45; border-radius:999px; padding:2px 9px; color:#7a5a1e; background:#fdf7e8; font-size:12px; font-weight:700; }
.assistant-intro { margin:8px 0 10px; color:var(--muted); font-size:13px; line-height:1.55; }
.assistant-messages { flex:1; min-height:180px; overflow:auto; display:grid; align-content:start; gap:10px; padding:8px 2px; border-top:1px solid var(--border); border-bottom:1px solid var(--border); }
.assistant-message { max-width:92%; border-radius:10px; padding:8px 10px; background:#f2f6f9; color:var(--ink); font-size:14px; line-height:1.55; }
.assistant-message.user { justify-self:end; background:var(--navy); color:#fff; }
.assistant-message p { margin:0; white-space:pre-wrap; overflow-wrap:anywhere; }
.assistant-role { display:block; margin-bottom:3px; font-size:11px; font-weight:700; letter-spacing:.04em; opacity:.7; }
.assistant-note { margin:10px 0 0; color:var(--muted); font-size:13px; }
.assistant-filled { margin:10px 0 0; padding:8px 10px; border-left:3px solid #2f7a55; background:#eef7f1; font-size:13px; line-height:1.6; }
.assistant-undo { border:0; background:none; padding:0; margin-left:8px; color:#1f5f80; font:inherit; font-size:13px; text-decoration:underline; cursor:pointer; }
.assistant-compose { margin-top:10px; }
.assistant-compose textarea { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:9px 10px; background:#fff; color:var(--ink); font:inherit; font-size:14px; line-height:1.55; resize:vertical; }
.assistant-compose-footer { display:flex; align-items:center; justify-content:space-between; gap:8px; margin-top:8px; }
.assistant-actions { display:flex; flex:none; align-items:center; gap:6px; }
.assistant-actions .button { flex:none; }
.assistant-compose-hint { min-width:0; margin:0; color:var(--muted); font-size:11px; line-height:1.5; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.assist-retry { margin-top:10px; }
.assistant-error { margin:8px 0 0; }
.assistant-disclaimer { margin:10px 0 0; color:var(--muted); font-size:11px; line-height:1.5; }
@media(max-width:980px) { .revise-workspace { grid-template-columns:1fr; } .assistant-panel { position:static; max-height:none; } }
</style>
