<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError } from '../../api/http'
import { simulationApi } from '../../api/simulation'
import type { ReverseInputRequest, VictimProfilePayload } from '../../api/types'

const props = defineProps<{ sessionId: string; accountId: string; roundNo: number; version: string;
  active: boolean; hintDelayMs: number | null; victim: VictimProfilePayload }>()
const emit = defineEmits<{ refresh: [] }>()
const draft = ref(''), hint = ref(''), error = ref('')
const busy = ref(false), submitted = ref(false)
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
  typed = false; typingSaved = false; notifying = false; claiming = false
  try { typed = sessionStorage.getItem(typingKey(round)) === '1' } catch { /* keep the in-memory flag */ }
}, { immediate: true })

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
  if (!props.active || !text || Array.from(text).length > 120 || busy.value || submitted.value) return
  if (!pending || pending.text !== text || pending.roundNo !== props.roundNo) {
    pending = { text, inputType: 'TEXT', roundNo: props.roundNo, expectedStateVersion: props.version,
      requestKey: crypto.randomUUID() }
  }
  const request = pending
  busy.value = true; error.value = ''
  try {
    await simulationApi.submitReverse(props.sessionId, request)
    if (alive && props.roundNo === request.roundNo) {
      submitted.value = true
      draft.value = ''; hint.value = ''
    }
  } catch (cause) {
    if (!alive || props.roundNo !== request.roundNo) return
    error.value = cause instanceof Error ? cause.message : '提交失败，请重试'
    if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500) pending = undefined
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
    <details open class="reverse-portrait" data-testid="reverse-portrait">
      <summary>AI 人物资料</summary>
      <p><strong>{{ victim.name }}</strong> · {{ victim.identity }} · {{ victim.gender }} · {{ victim.age }} 岁</p>
      <p>{{ victim.description }}</p>
    </details>
    <form v-if="active && !submitted" class="reverse-input" data-testid="reverse-input" @submit.prevent="submit">
      <label for="reverse-line">你的台词</label>
      <textarea id="reverse-line" v-model="draft" maxlength="240" rows="2" :disabled="busy"
        autocomplete="off" @input="onTyping" @compositionstart="onTyping" />
      <p v-if="hint" class="hint" role="status" data-testid="reverse-hint">{{ hint }}</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <button type="submit" :disabled="busy || !draft.trim() || Array.from(draft.trim()).length > 120">
        {{ busy ? '正在提交…' : '提交本轮' }}
      </button>
    </form>
  </section>
</template>

<style scoped>
.reverse-turn { display:grid; gap:8px; border:1px solid #506981; padding:10px 14px; border-radius:5px; background:#182b42; }
.reverse-portrait summary { cursor:pointer; font-weight:700; }
.reverse-portrait p,.hint,.reverse-input p[role=alert] { margin:5px 0 0; color:#d5e5f3; }
.reverse-input { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:6px 12px; align-items:end; }
.reverse-input label,.reverse-input textarea,.reverse-input p { grid-column:1; }
.reverse-input textarea { width:100%; box-sizing:border-box; padding:6px 10px; resize:vertical; border-radius:4px; }
.reverse-input button { grid-column:2; grid-row:2; padding:8px 14px; color:#172943; background:#ffc2a9; border:0; border-radius:4px; font-weight:700; }
.reverse-input button:disabled { opacity:.6; }
</style>
