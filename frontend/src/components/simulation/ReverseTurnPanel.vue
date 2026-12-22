<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError } from '../../api/http'
import { simulationApi } from '../../api/simulation'
import type { ReverseActionKind, ReverseDemo, ReverseInputRequest, Scenario, VictimProfilePayload } from '../../api/types'
import { newChatUuid } from '../../utils/chatUuid'
import ProfileDetail from '../ProfileDetail.vue'
import VoiceRecorder from '../VoiceRecorder.vue'

const props = defineProps<{ sessionId: string; accountId: string; roundNo: number; version: string;
  active: boolean; hintDelayMs: number | null; victim: VictimProfilePayload; scenarioCode: Scenario['code']; demo?: ReverseDemo }>()
const emit = defineEmits<{ refresh: [] }>()
const draft = ref(''), hint = ref(''), error = ref('')
const busy = ref(false), submitted = ref(false)
const voiceActive = ref(false), voiceStatus = ref('')
const actionKind = ref<ReverseActionKind | ''>('')
const actionDescription = ref('')
const editableActions: Partial<Record<ReverseActionKind, { label: string; placeholder: string }>> = {
  SHARE_SAMPLE: { label: '发送虚构资料', placeholder: '填写资料名称和要点' },
  SHARE_FEEDBACK: { label: '展示虚构群聊反馈', placeholder: '描述群聊中的反馈' },
  SHARE_PLATFORM: { label: '提供虚构平台说明', placeholder: '填写平台名称、用途或演练地址，如 portal.example' },
  CUSTOM: { label: '自定义动作', placeholder: '描述你的角色在场景中做了什么' },
}
const actionEditor = computed(() => actionKind.value ? editableActions[actionKind.value] : undefined)
const actionText = computed(() => actionEditor.value ? actionDescription.value.trim() : '')
const actionTooLong = computed(() => [...actionText.value].length > 240)
const missingActionText = computed(() => Boolean(actionEditor.value) && actionKind.value !== 'SHARE_SAMPLE' && !actionText.value)
const draftTooLong = computed(() => Array.from(draft.value.trim()).length > 120)
let typed = false, typingSaved = false, notifying = false, claiming = false
let pending: ReverseInputRequest | undefined
let timer: ReturnType<typeof setTimeout> | undefined
let alive = true

function typingKey(round: number) {
  return ['anti-scam.reverse-typed', props.accountId, props.sessionId, round].join('.')
}

watch(() => props.roundNo, (round, previous) => {
  if (previous !== undefined) {
    try { sessionStorage.removeItem(typingKey(previous)) } catch { /* storage may be unavailable */ }
  }
  draft.value = ''; hint.value = ''; error.value = ''; busy.value = false; submitted.value = false; pending = undefined
  voiceActive.value = false; voiceStatus.value = ''
  actionKind.value = ''; actionDescription.value = ''
  typed = false; typingSaved = false; notifying = false; claiming = false
  try { typed = sessionStorage.getItem(typingKey(round)) === '1' } catch { /* keep the in-memory flag */ }
}, { immediate: true })

watch(() => props.active, active => {
  if (!active) {
    voiceActive.value = false
    voiceStatus.value = ''
  }
})

async function saveTyping() {
  if (!typed || typingSaved || notifying || props.roundNo < 2 || props.roundNo > 3) return
  const round = props.roundNo
  notifying = true
  try {
    await simulationApi.reverseTyping(props.sessionId, round)
    if (alive && round === props.roundNo) typingSaved = true
  } catch { /* Retry when the next state arrives. No draft text is sent. */ }
  finally { if (alive && round === props.roundNo) notifying = false }
}

function onTyping() {
  if (props.roundNo < 2 || props.roundNo > 3) return
  typed = true; hint.value = ''; clearTimeout(timer)
  try { sessionStorage.setItem(typingKey(props.roundNo), '1') } catch { /* keep the in-memory flag */ }
  void saveTyping()
}

function appendTranscript(value: string) {
  if (!props.active || busy.value || submitted.value) return
  const text = value.replace(/\s+/g, ' ').trim()
  if (!text) return
  draft.value = [draft.value.trim(), text].filter(Boolean).join(' ')
  error.value = ''
  onTyping()
}

watch(() => [props.roundNo, props.active, props.hintDelayMs] as const, ([round, active, delay]) => {
  clearTimeout(timer)
  if (active) void saveTyping()
  if (!active || delay == null || round < 1 || round > 3 || hint.value || typed || claiming) return
  async function claim() {
    if (!alive || !props.active || props.roundNo !== round || typed || claiming || props.hintDelayMs == null) return
    claiming = true
    try {
      const result = await simulationApi.reverseHint(props.sessionId, round)
      if (result.text && alive && props.active && props.roundNo === round && !typed && !submitted.value) {
        hint.value = result.text
        await nextTick()
        if (alive && props.active && props.roundNo === round && !typed && hint.value)
          void simulationApi.reverseHint(props.sessionId, round, true).catch(() => undefined)
      }
    } catch { /* The server remains authoritative after a lost response. */ }
    finally {
      if (alive && props.roundNo === round) {
        claiming = false
        if (!hint.value && props.active && !typed) {
          emit('refresh')
          timer = setTimeout(claim, 1000)
        }
      }
    }
  }
  timer = setTimeout(claim, delay)
}, { immediate: true })

async function submit() {
  const text = draft.value.trim()
  if (!props.active || !text || draftTooLong.value || actionTooLong.value || missingActionText.value
      || voiceActive.value || busy.value || submitted.value) return
  const action = actionKind.value || undefined
  const description = actionText.value || undefined
  if (!pending || pending.text !== text || pending.roundNo !== props.roundNo || pending.actionKind !== action
      || pending.actionDescription !== description) {
    const request = { text, roundNo: props.roundNo, expectedStateVersion: props.version, requestKey: newChatUuid() }
    pending = action ? { ...request, inputType: 'ACTION', actionKind: action, actionDescription: description }
      : { ...request, inputType: 'TEXT' }
  }
  const request = pending
  busy.value = true; error.value = ''
  try {
    await simulationApi.submitReverse(props.sessionId, request)
    if (alive && props.roundNo === request.roundNo) {
      submitted.value = true
      draft.value = ''; hint.value = ''; actionDescription.value = ''
    }
  } catch (cause) {
    if (!alive || props.roundNo !== request.roundNo) return
    if (cause instanceof ApiError) {
      const unsupportedAction = request.inputType === 'ACTION'
        && cause.fieldErrors.some(field => field.field === 'actionKind' && field.code === 'VALUE_INVALID')
      error.value = unsupportedAction
        ? '当前后端无法识别所选动作。请更新并重启后端后重试。'
        : cause.fieldErrors.map(field => field.message).join('；') || cause.message
      if (cause.status >= 400 && cause.status < 500) pending = undefined
    } else {
      error.value = cause instanceof Error ? cause.message : '提交失败，请重试'
    }
  } finally {
    if (alive && props.roundNo === request.roundNo) {
      busy.value = false
      emit('refresh')
    }
  }
}

onBeforeUnmount(() => { alive = false; clearTimeout(timer) })
</script>

<template>
  <section class="reverse-turn" data-testid="reverse-turn">
    <details v-if="demo?.opened" class="exercise-preview" open data-testid="reverse-demo">
      <summary>场内体验页 · 演练账户</summary>
      <p>积分余额 <strong>{{ demo.points }}</strong> 演练积分</p>
      <p>仅用于本场反诈演练。</p>
    </details>
    <p v-if="active && !submitted && hint" id="reverse-hint" class="hint" role="status" data-testid="reverse-hint">
      <strong>{{ roundNo === 1 ? '开场提示' : '本轮提示' }}</strong><span>{{ hint }}</span>
    </p>
    <form v-if="active && !submitted" class="reverse-input" data-testid="reverse-input" @submit.prevent="submit">
      <label for="reverse-line">你的台词</label>
      <textarea id="reverse-line" v-model="draft" maxlength="240" rows="2" :disabled="busy"
        :aria-describedby="hint ? 'reverse-hint' : undefined" autocomplete="off"
        @input="onTyping" @compositionstart="onTyping" />
      <p v-if="draftTooLong" role="alert">每轮台词最多 120 字，请缩短后提交。</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <div class="exercise-actions">
        <label for="reverse-action">本轮动作</label>
        <select id="reverse-action" v-model="actionKind" :disabled="busy" @change="onTyping">
          <option value="">只发台词</option>
          <option v-for="(item, kind) in editableActions" :key="kind" :value="kind">{{ item?.label }}</option>
          <template v-if="scenarioCode === 'FAKE_INVESTMENT' || scenarioCode === 'TASK_REBATE'">
            <option v-if="!demo?.opened" value="OPEN_DEMO">开通场内体验页</option>
            <option v-else value="SHOW_RETURN">展示演练收益（+20 积分）</option>
          </template>
        </select>
      </div>
      <div v-if="actionEditor" class="exercise-preview exercise-editor" data-testid="reverse-action-preview">
        <label for="reverse-action-description">动作说明</label>
        <textarea id="reverse-action-description" v-model="actionDescription" rows="2" maxlength="480"
          :placeholder="actionEditor.placeholder" :required="actionKind !== 'SHARE_SAMPLE'" :disabled="busy" autocomplete="off"
          @input="onTyping" @compositionstart="onTyping" />
        <p v-if="actionKind === 'SHARE_PLATFORM'">演练地址用 .example 结尾，场内以文字展示。</p>
        <p v-if="actionTooLong" role="alert">动作说明最多 240 字。</p>
      </div>
      <p v-else-if="actionKind === 'OPEN_DEMO'" class="exercise-preview">提交后会在演练中展示体验页，初始余额为 0 演练积分。</p>
      <p v-else-if="actionKind === 'SHOW_RETURN'" class="exercise-preview">提交后，场内体验页增加 20 演练积分。</p>
      <div class="reverse-actions">
        <div v-if="!busy" class="reverse-voice">
          <VoiceRecorder :key="`${sessionId}-${roundNo}`" purpose="REVERSE" :max-seconds="60"
            compact :show-result="false" :show-message="false" @recording="onTyping"
            @activity="voiceActive = $event" @status="voiceStatus = $event" @transcribed="appendTranscript" />
          <span>语音输入</span>
          <p v-if="voiceStatus" class="voice-status" role="status" data-testid="reverse-voice-status">{{ voiceStatus }}</p>
        </div>
        <button type="submit" :disabled="busy || voiceActive || !draft.trim() || draftTooLong || actionTooLong || missingActionText">
          {{ busy ? '正在提交…' : '提交本轮' }}
        </button>
      </div>
    </form>
    <details open class="reverse-portrait" data-testid="reverse-portrait">
      <summary>AI 人物资料</summary>
      <ProfileDetail :profile="victim" :selected-scenario-code="scenarioCode" show-financial-section />
    </details>
  </section>
</template>

<style scoped>
.reverse-turn { display:grid; gap:8px; border:1px solid #506981; padding:10px 14px; border-radius:5px; background:#182b42; }
.reverse-portrait summary { cursor:pointer; font-weight:700; }
.reverse-portrait :deep(.profile-detail) { margin-top:12px; }
.reverse-portrait :deep(.detail-avatar) { width:72px; height:72px; border-radius:6px; object-fit:cover; }
.reverse-portrait :deep(h3) { margin:6px 0 8px; }
.reverse-portrait :deep(dl) { display:grid; grid-template-columns:7em minmax(0,1fr); gap:5px 10px; margin:0; }
.reverse-portrait :deep(dd) { margin:0; color:#d5e5f3; overflow-wrap:anywhere; white-space:pre-line; }
.hint { display:flex; flex-wrap:wrap; gap:4px 10px; margin:0; padding:8px 10px; border-left:3px solid #ffc2a9; background:#223b54; color:#e8f3fb; }
.reverse-input p[role=alert] { margin:5px 0 0; color:#d5e5f3; }
.reverse-input { display:grid; gap:6px; }
.reverse-input textarea { width:100%; box-sizing:border-box; padding:6px 10px; resize:vertical; border-radius:4px; }
.exercise-actions { display:flex; flex-wrap:wrap; align-items:center; gap:6px 10px; }
.exercise-actions select { min-width:0; max-width:100%; padding:6px 8px; border:1px solid #aebfce; border-radius:4px; }
.exercise-preview { margin:0; padding:8px 10px; border:1px solid #627e97; border-radius:4px; background:#20394f; color:#e8f3fb; }
.exercise-preview summary { cursor:pointer; font-weight:700; }
.exercise-preview p { margin:4px 0 0; }
.exercise-editor { display:grid; gap:5px; }
.reverse-actions { display:flex; flex-wrap:wrap; justify-content:space-between; align-items:center; gap:8px 12px; }
.reverse-voice { flex:1 1 240px; display:flex; flex-wrap:wrap; align-items:center; gap:6px 8px; min-width:0; }
.reverse-voice :deep(.voice-mic-button::after) { left:0; right:auto; width:min(280px,calc(100vw - 64px)); }
.reverse-voice :deep(.compact-action),.reverse-voice :deep(.voice-clock) { color:#e8f3fb; }
.reverse-voice :deep(.compact-action) { background:#263e57; border-color:#7591ac; }
.voice-status { margin:0; color:#d5e5f3; font-size:13px; }
.reverse-actions > button { margin-inline-start:auto; padding:8px 14px; color:#172943; background:#ffc2a9; border:0; border-radius:4px; font-weight:700; }
.reverse-actions > button:disabled { opacity:.6; }
</style>
