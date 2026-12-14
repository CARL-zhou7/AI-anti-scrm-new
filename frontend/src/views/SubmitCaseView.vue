<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ApiError } from '../api/http'
import { casesApi, categories, categoryText, newRequestKey } from '../api/cases'
import type { CaseAssistDraft, Category, SourceInput } from '../api/cases'
import SourceEditor from '../components/SourceEditor.vue'
import AmountField from '../components/AmountField.vue'
import VoiceRecorder from '../components/VoiceRecorder.vue'
import { useVoiceInsert } from '../composables/useVoiceInsert'
import { useAuthStore } from '../stores/auth'
import type { AmountMode } from '../components/AmountField.vue'

const router = useRouter()
const auth = useAuthStore()
const currentUserId = computed(() => auth.account?.id ?? '')
const identityEpoch = ref(0)
const category = ref<Category>(categories[0].value)
const text = ref('')
const textEl = ref<HTMLTextAreaElement | null>(null)
const sources = ref<SourceInput[]>([])
const newsUrl = ref('')
const amountMode = ref<AmountMode>('UNKNOWN')
const amount = ref('')
const busy = ref(false), error = ref('')
const bodyVoice = ref('')
const bodyVoiceStatus = ref('点击麦克风可把口述转成文字，插入当前光标位置。')
const bodyTranscriptId = ref<number | null>(null)
const bodyTranscriptOwner = ref('')
const assistantVoice = ref('')
const { captureSelection, insertAtCursor, replaceSelection } = useVoiceInsert(text, textEl)
// Kept for the lifetime of the form so a failed request can be safely retried without a second draft.
const requestKey = ref(newRequestKey())

// The old unscoped key is deliberately never read or migrated: its owner cannot be proven.
const DRAFT_PREFIX = 'anti-scam:case-draft:new:v1:user:'
const savedDraftAt = ref('')
const saveNotice = ref('')
const hasSavedDraft = computed(() => Boolean(savedDraftAt.value))

interface SavedDraft {
  category: Category
  text: string
  sources: SourceInput[]
  newsUrl: string
  amountMode: AmountMode
  amount: string
  savedAt: string
}

function draftKey(userId: string) {
  return `${DRAFT_PREFIX}${userId}`
}

function readSavedDraft(userId: string): SavedDraft | null {
  if (!userId) return null
  try {
    const raw = localStorage.getItem(draftKey(userId))
    if (!raw) return null
    const value = JSON.parse(raw) as Partial<SavedDraft>
    if (typeof value.text !== 'string' || typeof value.savedAt !== 'string') return null
    const validModes: AmountMode[] = ['UNKNOWN', 'ZERO', 'AMOUNT']
    const restoredCategory = typeof value.category === 'string' && value.category.trim().length >= 2
      && value.category.trim().length <= 32 ? value.category.trim() : categories[0].value
    return {
      category: restoredCategory,
      text: value.text,
      sources: Array.isArray(value.sources) ? value.sources.filter(source => source && typeof source.quote === 'string') : [],
      newsUrl: typeof value.newsUrl === 'string' ? value.newsUrl : '',
      amountMode: validModes.includes(value.amountMode as AmountMode) ? value.amountMode as AmountMode : 'UNKNOWN',
      amount: typeof value.amount === 'string' ? value.amount : '',
      savedAt: value.savedAt,
    }
  } catch {
    return null
  }
}

function saveDraft() {
  error.value = ''
  const userId = currentUserId.value
  if (!userId) {
    error.value = '登录状态未确认，不能保存本机草稿；请重新登录后再试'
    return
  }
  if (!text.value.trim() && sources.value.length === 0) {
    error.value = '还没有可保存的内容，请先填写案例正文或来源'
    return
  }
  const value: SavedDraft = {
    category: category.value,
    text: text.value,
    sources: sources.value.map(source => ({ ...source })),
    newsUrl: newsUrl.value,
    amountMode: amountMode.value,
    amount: amount.value,
    savedAt: new Date().toISOString(),
  }
  try {
    localStorage.setItem(draftKey(userId), JSON.stringify(value))
    savedDraftAt.value = value.savedAt
    saveNotice.value = '案例已保存到当前账号的本机浏览器草稿，不会提交审核，也不会自动公开。'
  } catch {
    error.value = '本机存储不可用，保存失败；请复制正文另存，或直接提交。'
  }
}

function restoreDraft() {
  const userId = currentUserId.value
  if (!userId) {
    error.value = '登录状态未确认，不能恢复本机草稿'
    return
  }
  const value = readSavedDraft(userId)
  if (!value) {
    savedDraftAt.value = ''
    error.value = '没有找到可恢复的本机草稿'
    return
  }
  category.value = categoryText(value.category)
  text.value = value.text
  sources.value = value.sources.map(source => ({ ...source }))
  newsUrl.value = value.newsUrl
  amountMode.value = value.amountMode
  amount.value = value.amount
  bodyTranscriptId.value = null
  bodyTranscriptOwner.value = ''
  bodyVoice.value = ''
  savedDraftAt.value = value.savedAt
  saveNotice.value = '已恢复当前账号的本机草稿；请核对后再提交。'
  error.value = ''
}

function removeDraft() {
  const userId = currentUserId.value
  if (!userId) return
  try { localStorage.removeItem(draftKey(userId)) } catch { /* ignore unavailable storage */ }
  savedDraftAt.value = ''
  saveNotice.value = '已删除当前账号的本机草稿。'
}

function savedAtLabel(value: string) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false })
}

const count = computed(() => text.value.length)
const amountOptions = [
  { value: 'UNKNOWN' as AmountMode, label: '金额未知（不填写）' },
  { value: 'ZERO' as AmountMode, label: '明确为零元' },
  { value: 'AMOUNT' as AmountMode, label: '填写具体金额' },
]

interface ChatMessage { id: number; role: 'assistant' | 'user'; text: string }
function initialMessages(): ChatMessage[] {
  return [{
    id: 0,
    role: 'assistant',
    text: '把一条新闻或案例经过粘贴到下面。我会整理成投稿草稿，并自动填到左侧表单；提交前请核对，AI 可能会出错。',
  }]
}
const messages = ref<ChatMessage[]>(initialMessages())
const news = ref('')
const assistantBusy = ref(false)
const assistantError = ref('')
const messagesEl = ref<HTMLElement | null>(null)
const lastFill = ref<ReturnType<typeof snapshot> | null>(null)
const filled = ref(false)
let nextMessageId = 1

function clearPageState() {
  category.value = categories[0].value
  text.value = ''
  sources.value = []
  newsUrl.value = ''
  amountMode.value = 'UNKNOWN'
  amount.value = ''
  busy.value = false
  error.value = ''
  bodyVoice.value = ''
  bodyVoiceStatus.value = '点击麦克风可把口述转成文字，插入当前光标位置。'
  bodyTranscriptId.value = null
  bodyTranscriptOwner.value = ''
  assistantVoice.value = ''
  news.value = ''
  assistantBusy.value = false
  assistantError.value = ''
  messages.value = initialMessages()
  nextMessageId = 1
  lastFill.value = null
  filled.value = false
  saveNotice.value = ''
  requestKey.value = newRequestKey()
}

watch(currentUserId, userId => {
  // Invalidate every request that started for the previous identity before clearing its visible state.
  identityEpoch.value += 1
  clearPageState()
  savedDraftAt.value = userId ? (readSavedDraft(userId)?.savedAt ?? '') : ''
}, { immediate: true })

function snapshot() {
  return {
    category: category.value,
    text: text.value,
    sources: sources.value.map(source => ({ ...source })),
    newsUrl: newsUrl.value,
    amountMode: amountMode.value,
    amount: amount.value,
  }
}

function addMessage(role: ChatMessage['role'], message: string) {
  messages.value.push({ id: nextMessageId++, role, text: message })
  void scrollToEnd()
}

async function scrollToEnd() {
  await nextTick()
  const element = messagesEl.value
  if (element) element.scrollTop = element.scrollHeight
}

function describeDraft(draft: CaseAssistDraft) {
  const parts = [`场景：${categoryText(draft.category)}`, `正文：${draft.text.length} 字`]
  parts.push(draft.sources.length ? `来源：${draft.sources.length} 条` : '来源：未提取')
  if (draft.reportedAmountYuan === null || draft.reportedAmountYuan === undefined) {
    parts.push('金额：未提取')
  } else {
    parts.push(`金额：${draft.reportedAmountYuan} 元`)
  }
  return parts.join(' · ')
}

function applyDraft(draft: CaseAssistDraft) {
  lastFill.value = snapshot()
  category.value = categoryText(draft.category)
  text.value = draft.text
  sources.value = draft.sources.map(source => ({ ...source }))
  // The new text no longer comes from the recorded draft, so its transcript must not be attached.
  bodyTranscriptId.value = null
  bodyTranscriptOwner.value = ''
  bodyVoice.value = ''
  if (draft.reportedAmountYuan === null || draft.reportedAmountYuan === undefined) {
    amountMode.value = 'UNKNOWN'
    amount.value = ''
  } else if (draft.reportedAmountYuan === 0) {
    amountMode.value = 'ZERO'
    amount.value = ''
  } else {
    amountMode.value = 'AMOUNT'
    amount.value = String(draft.reportedAmountYuan)
  }
  error.value = ''
  filled.value = true
}

async function analyzeNews() {
  assistantError.value = ''
  const content = news.value.trim()
  if (content.length < 10) {
    assistantError.value = '请先粘贴至少 10 个字的新闻内容'
    return
  }
  const epoch = identityEpoch.value
  const userId = currentUserId.value
  if (!userId) {
    assistantError.value = '登录状态未确认，请重新登录后再使用 AI 助手'
    return
  }
  addMessage('user', content)
  assistantBusy.value = true
  try {
    const draft = await casesApi.assist(content)
    if (epoch !== identityEpoch.value || currentUserId.value !== userId) return
    applyDraft(draft)
    // Clear only the exact text that was sent; anything typed or transcribed while the request ran stays.
    if (news.value.trim() === content) news.value = ''
    addMessage('assistant', `${draft.summary || '已整理为投稿草稿'} 已自动填入左侧表单。${describeDraft(draft)}`)
  } catch (cause) {
    if (epoch !== identityEpoch.value || currentUserId.value !== userId) return
    assistantError.value = cause instanceof ApiError
      ? cause.message
      : 'AI 整理失败，请稍后重试；左侧内容未被修改'
    addMessage('assistant', assistantError.value)
  } finally {
    if (epoch === identityEpoch.value) assistantBusy.value = false
    if (epoch === identityEpoch.value) void scrollToEnd()
  }
}

function assistantKeydown(event: KeyboardEvent) {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return
  event.preventDefault()
  if (!assistantBusy.value) void analyzeNews()
}

function undoFill() {
  if (!lastFill.value) return
  category.value = lastFill.value.category
  text.value = lastFill.value.text
  sources.value = lastFill.value.sources.map(source => ({ ...source }))
  newsUrl.value = lastFill.value.newsUrl
  amountMode.value = lastFill.value.amountMode
  amount.value = lastFill.value.amount
  bodyTranscriptId.value = null
  bodyTranscriptOwner.value = ''
  bodyVoice.value = ''
  lastFill.value = null
  filled.value = false
  addMessage('assistant', '已撤销本次自动填入，左侧恢复为填入前的内容。')
}

function onAssistantTranscribed(value: string) {
  if (!currentUserId.value) return
  news.value = value
  assistantError.value = ''
}

function onBodyTranscribed(value: string) {
  if (!currentUserId.value || !value.trim()) return
  // A new recording supersedes any earlier transcript until its own READY id arrives.
  bodyTranscriptId.value = null
  bodyTranscriptOwner.value = ''
  const field = textEl.value
  if (field && field.selectionStart !== field.selectionEnd) replaceSelection(value)
  else insertAtCursor(value)
  void nextTick(() => {
    bodyVoiceStatus.value = '转写文字已写入案例正文；选区之外的内容没有改变，可继续编辑或撤销。'
  })
}

function onBodyTranscriptAccepted(value: string, transcriptId: string) {
  const userId = currentUserId.value
  const numericId = Number(transcriptId)
  if (!userId || !value.trim() || !Number.isSafeInteger(numericId) || numericId <= 0) return
  bodyTranscriptId.value = numericId
  bodyTranscriptOwner.value = userId
}

function validateSources(): SourceInput[] | null {
  const cleaned: SourceInput[] = []
  for (const source of sources.value) {
    const quote = source.quote.trim()
    if (!quote) { error.value = '每条来源都需要填写摘录，或删除该条来源'; return null }
    const locator = source.locator?.trim()
    cleaned.push({ type: source.type, quote, ...(locator ? { locator } : {}) })
  }
  return cleaned
}

// The optional news link is stored as a dedicated LINK evidence row whose locator is the public URL. The
// community projection only ever turns a LINK locator into a clickable public link, so no other field can leak.
function validateNewsLink(): SourceInput | null | undefined {
  const url = newsUrl.value.trim()
  if (!url) return null
  if (url.length > 500 || !/^https?:\/\/[^\s]+$/i.test(url)) {
    error.value = '新闻链接需以 http:// 或 https:// 开头，且不能包含空格'
    return undefined
  }
  return { type: 'LINK', locator: url, quote: '新闻原文' }
}

async function submit() {
  error.value = ''
  const userId = currentUserId.value
  if (!userId) { error.value = '登录状态未确认，不能提交；请重新登录后再试'; return }
  const epoch = identityEpoch.value
  const scenario = category.value.trim()
  if (scenario.length < 2 || scenario.length > 32) { error.value = '请填写 2–32 个字符的诈骗场景'; return }
  if (!text.value.trim()) { error.value = '请填写案例正文'; return }
  if (count.value > 16000) { error.value = '案例正文最多 16000 字'; return }
  const cleaned = validateSources()
  if (!cleaned) return
  const linkSource = validateNewsLink()
  if (linkSource === undefined) return
  const finalSources = linkSource
    ? [...cleaned.filter(source => !(source.type === 'LINK' && source.locator === linkSource.locator)), linkSource]
    : cleaned
  let reportedAmountYuan: number | undefined
  if (amountMode.value === 'ZERO') reportedAmountYuan = 0
  if (amountMode.value === 'AMOUNT') {
    if (!/^\d+$/.test(amount.value) || Number(amount.value) > 4294967295) {
      error.value = '请填写 0 到 4294967295 之间的整元金额'; return
    }
    reportedAmountYuan = Number(amount.value)
  }
  const transcriptId = bodyTranscriptId.value !== null && bodyTranscriptOwner.value === userId
    ? bodyTranscriptId.value
    : undefined
  busy.value = true
  try {
    const write = await casesApi.create({
      category: scenario, text: text.value, sources: finalSources, requestKey: requestKey.value,
      ...(reportedAmountYuan === undefined ? {} : { reportedAmountYuan }),
      ...(transcriptId === undefined ? {} : { transcriptId }),
    })
    // A response that arrives after an account switch belongs to the previous identity and must not navigate.
    if (epoch !== identityEpoch.value || currentUserId.value !== userId) return
    try { localStorage.removeItem(draftKey(userId)) } catch { /* ignore unavailable storage */ }
    savedDraftAt.value = ''
    // Stay on the detail page and let it poll this exact version, then show the result modal.
    await router.push({ path: `/cases/${write.topicId}`, query: { submitted: write.versionId } })
  } catch (cause) {
    if (epoch !== identityEpoch.value || currentUserId.value !== userId) return
    error.value = cause instanceof ApiError
      ? [cause.message, ...cause.fieldErrors.map(field => `${field.field}：${field.message}`)].join('；')
      : '投稿提交失败，请稍后重试；已保留你填写的内容'
  } finally {
    if (epoch === identityEpoch.value) busy.value = false
  }
}
</script>

<template>
  <div class="home-layout case-page" data-testid="submit-case">
    <header class="configuration-section case-heading"><span class="eyebrow">志愿者投稿</span><h1>提交真实案例</h1>
      <p>案例默认私密保存，仅用于内容检查和人工复核。通过社区准入门槛不会自动公开，也不会进入下游社区。</p>
    </header>
    <div class="case-workspace">
      <form class="configuration-section case-form" novalidate @submit.prevent="submit">
        <label>
          <span>诈骗场景</span>
          <input v-model="category" list="case-category-options" maxlength="32" data-testid="case-category" placeholder="可输入或选择场景，例如：冒充公检法诈骗" />
          <datalist id="case-category-options">
            <option v-for="item in categories" :key="item.value" :value="item.value">{{ item.hint }}</option>
          </datalist>
          <span class="field-help">可选择常见场景，也可以直接输入 AI 从材料中提炼出的场景名称（2–32 个字符）。</span>
        </label>
        <div class="case-field-head">
          <label for="case-text">案例正文</label>
          <VoiceRecorder :key="`body-${currentUserId}`" v-model:text="bodyVoice" compact :show-result="false" :show-message="false" label="正文录音转文字" @status="bodyVoiceStatus = $event" @transcribed="onBodyTranscribed" @accepted="onBodyTranscriptAccepted" />
        </div>
        <textarea id="case-text" ref="textEl" v-model="text" rows="12" maxlength="16000" data-testid="case-text" placeholder="请描述骗局如何开始、如何推进、涉及哪些话术或材料。请使用合成或已获准脱敏的内容，不要填写真实姓名、账号、电话或地址。" @select="captureSelection" @keyup="captureSelection" @mouseup="captureSelection" @click="captureSelection" @input="captureSelection"></textarea>
        <p class="field-help" :class="{ 'field-error': count > 16000 }" data-testid="text-count">{{ count }} / 16000 字</p>
        <p class="body-voice-status" data-testid="body-voice-status" role="status">{{ bodyVoiceStatus }}</p>
        <label>
          <span>新闻链接（可选）</span>
          <input v-model="newsUrl" maxlength="500" data-testid="case-news-url" placeholder="https://…（公开新闻原文链接）" />
          <span class="field-help">如有公开新闻报道，可填写原文链接；社区只展示这一条可公开的新闻链接。未填写时社区不会显示新闻链接区块。</span>
        </label>
        <SourceEditor v-model="sources" />
        <AmountField v-model:mode="amountMode" v-model:amount="amount" :options="amountOptions" />
        <p v-if="error" class="error-message" data-testid="case-error" role="alert">{{ error }}</p>
        <p v-if="saveNotice" class="success-message" data-testid="case-save-status" role="status">{{ saveNotice }}</p>
        <div class="case-actions">
          <button class="button button-primary" type="submit" data-testid="case-submit" :disabled="busy" :aria-busy="busy">{{ busy ? '正在提交…' : '提交真实案例' }}</button>
          <button class="button button-light" type="button" data-testid="case-save" @click="saveDraft">保存案例</button>
          <button v-if="hasSavedDraft" class="button button-light" type="button" data-testid="case-restore" @click="restoreDraft">恢复本机草稿</button>
          <button v-if="hasSavedDraft" class="button button-light" type="button" data-testid="case-discard" @click="removeDraft">删除本机草稿</button>
          <RouterLink class="button button-light" to="/cases">返回我的投稿</RouterLink>
        </div>
        <p v-if="hasSavedDraft" class="field-help" data-testid="case-saved-at">本机草稿保存于 {{ savedAtLabel(savedDraftAt) }}；只保存在当前浏览器，未提交审核。</p>
      </form>

      <aside class="assistant-panel" data-testid="case-assistant" aria-label="AI 投稿助手">
        <header class="assistant-heading">
          <div><span class="eyebrow">AI 投稿助手</span><h2>粘贴新闻，自动整理</h2></div>
          <span class="assistant-badge">试用</span>
        </header>
        <p class="assistant-intro">把新闻或案例经过粘贴进来，AI 会提取分类、正文、来源和金额，并自动填入左侧。它只生成草稿，不会直接提交或发布。粘贴内容会发送给已配置的模型服务用于整理，请先删除真实姓名、联系方式和账号。</p>
        <div ref="messagesEl" class="assistant-messages" aria-live="polite">
          <div v-for="message in messages" :key="message.id" :class="['assistant-message', message.role]">
            <span class="assistant-role">{{ message.role === 'user' ? '你' : 'AI 助手' }}</span>
            <p>{{ message.text }}</p>
          </div>
        </div>
        <p v-if="assistantError" class="error-message assistant-error" data-testid="assistant-error" role="alert">{{ assistantError }}</p>
        <p v-if="filled" class="assistant-filled" data-testid="assistant-filled">已自动填入左侧表单，请核对后再提交。<button type="button" class="assistant-undo" data-testid="assistant-undo" @click="undoFill">撤销本次填入</button></p>
        <form class="assistant-compose" data-testid="assistant-form" @submit.prevent="analyzeNews">
          <textarea v-model="news" rows="4" maxlength="16000" data-testid="assistant-input" placeholder="例如：把一条关于虚假投资理财的新闻粘贴到这里…" @keydown="assistantKeydown"></textarea>
          <div class="assistant-compose-footer">
            <span class="assistant-compose-hint" title="Shift+Enter 换行">{{ news.length }} / 16000 字 · Enter 发送</span>
            <div class="assistant-actions">
              <VoiceRecorder :key="`assistant-${currentUserId}`" v-model:text="assistantVoice" compact :show-result="false" label="助手录音转文字" @transcribed="onAssistantTranscribed" />
              <button class="button button-primary" type="submit" data-testid="assistant-analyze" :disabled="assistantBusy || news.trim().length === 0" :aria-busy="assistantBusy">{{ assistantBusy ? '整理中…' : '分析并填入' }}</button>
            </div>
          </div>
        </form>
        <p class="assistant-disclaimer">AI 可能整理错误或遗漏；请逐项核对，不要提交真实姓名、联系方式、账号或未获准使用的材料。</p>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.case-heading { border-top:3px solid var(--navy); background:var(--ice); }
.case-heading h1 { margin-bottom:8px; }
.case-heading p { color:var(--muted); margin:0; }
.case-workspace { display:grid; grid-template-columns:minmax(0,1.35fr) minmax(300px,.85fr); gap:18px; align-items:start; }
.case-form { max-width:none; min-width:0; }
.case-form label { margin:15px 0 6px; }
.case-form label > span:first-child { display:block; margin-bottom:4px; font-size:14px; font-weight:650; }
.case-field-head { display:flex; align-items:center; justify-content:space-between; gap:8px; margin:15px 0 6px; }
.case-field-head label { margin:0; font-size:14px; font-weight:650; }
.case-form .field-help { font-weight:400; }
.case-form select,.case-form textarea,.case-form input { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:10px 12px; background:#fff; color:var(--ink); font:inherit; }
.case-form textarea { resize:vertical; line-height:1.6; }
.body-voice-status { min-height:18px; margin:2px 0 8px; color:var(--muted); font-size:12px; line-height:1.5; }
.case-actions { display:flex; flex-wrap:wrap; gap:10px; margin-top:18px; }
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
.assistant-filled { margin:10px 0 0; padding:8px 10px; border-left:3px solid #2f7a55; background:#eef7f1; font-size:13px; line-height:1.6; }
.assistant-undo { border:0; background:none; padding:0; margin-left:8px; color:#1f5f80; font:inherit; font-size:13px; text-decoration:underline; cursor:pointer; }
.assistant-compose { margin-top:10px; }
.assistant-compose textarea { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:9px 10px; background:#fff; color:var(--ink); font:inherit; font-size:14px; line-height:1.55; resize:vertical; }
.assistant-compose-footer { display:flex; align-items:center; justify-content:space-between; gap:8px; margin-top:8px; }
.assistant-compose-hint { min-width:0; margin:0; color:var(--muted); font-size:11px; line-height:1.5; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.assistant-actions { display:flex; align-items:center; gap:8px; flex:none; margin-left:auto; }
.assistant-actions .button { flex:none; }
.assistant-error { margin:8px 0 0; }
.assistant-disclaimer { margin:10px 0 0; color:var(--muted); font-size:11px; line-height:1.5; }
@media(max-width:980px) { .case-workspace { grid-template-columns:1fr; } .assistant-panel { position:static; max-height:none; } }
@media(max-width:520px) { .assistant-actions { width:100%; margin-left:0; justify-content:flex-end; } }
</style>
