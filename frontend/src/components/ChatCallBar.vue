<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useChatCalls } from '../stores/chatCalls'
import ChatCallRecording from './ChatCallRecording.vue'

const props = defineProps<{ accountId?: string }>()
const calls = useChatCalls()
const time = ref(Date.now())
const analyze = ref(false)
watch(() => calls.current?.callId, () => { analyze.value = false })
const recordingLabel = computed(() => ({ OFF: '未录音', PENDING: '等待双方同意录音', STARTING: '正在启动录音',
  RECORDING: '正在录音', FINALIZING: '正在整理录音', READY: '录音已就绪', PARTIAL: '部分录音可用',
  FAILED: '录音未成功', EXPIRED: '录音已过期' })[calls.current?.recordingStatus || 'OFF'])
const inbound = computed(() => props.accountId === calls.current?.calleeId)
const elapsed = computed(() => {
  const call = calls.current
  const ms = call?.status === 'ACTIVE' && call.connectedAt
    ? Math.max(0, time.value - Date.parse(call.connectedAt))
    : call?.durationMs ?? 0
  const seconds = Math.floor(ms / 1000)
  return [Math.floor(seconds / 60), seconds % 60].map(value => String(value).padStart(2, '0')).join(':')
})
const descriptions = {
  CONNECTING: '正在连接语音',
  ACTIVE: '语音通话中',
  ENDED: '通话结束',
  CANCELED: '已取消',
  REJECTED: '已拒绝',
  MISSED: '未接听',
  BUSY: '当前忙线',
  FAILED: '未能接通',
} as const

let timer: ReturnType<typeof setInterval> | undefined
watch(() => [calls.active, calls.current?.recordingStatus] as const, ([active, recording]) => {
  clearInterval(timer)
  if (active || recording === 'FINALIZING') {
    time.value = Date.now()
    let ticks = 0
    timer = setInterval(() => {
      time.value = Date.now()
      if (++ticks % 5 === 0) void calls.refresh()
    }, 1000)
  }
}, { immediate: true })
onBeforeUnmount(() => clearInterval(timer))
</script>

<template>
  <aside v-if="calls.current" class="call-bar" aria-label="语音通话">
    <div class="call-heading">
      <strong>{{ calls.current.peerUsername }}</strong>
      <span v-if="calls.current.status === 'ACTIVE'">{{ elapsed }}</span>
      <button v-if="!calls.active" type="button" class="text-button" aria-label="关闭通话提示" @click="calls.dismiss">关闭</button>
    </div>
    <p role="status">
      {{ calls.current.status === 'RINGING' ? (inbound ? '语音来电' : '等待对方接听') : descriptions[calls.current.status] }}
      <small v-if="calls.current.connectedAt"> · {{ recordingLabel }}</small>
    </p>
    <p v-if="calls.error" role="alert">{{ calls.error }}</p>
    <div class="call-actions">
      <template v-if="calls.current.status === 'RINGING' && inbound">
        <button type="button" class="button" :disabled="calls.busy" @click="calls.action('ACCEPT')">接听</button>
        <button type="button" class="button button-light" :disabled="calls.busy" @click="calls.action('REJECT')">拒绝</button>
      </template>
      <button v-else-if="calls.current.status === 'RINGING' && calls.ownsCall" type="button"
        class="button button-light" :disabled="calls.busy" @click="calls.action('CANCEL')">取消呼叫</button>
      <template v-else-if="calls.active && calls.ownsCall">
        <button v-if="calls.audioBlocked" type="button" class="button" @click="calls.resumeAudio">开启声音</button>
        <button type="button" class="button button-light" :disabled="calls.busy" @click="calls.action('HANGUP')">挂断</button>
      </template>
      <small v-else-if="calls.active">此通话由另一页面或设备控制</small>
    </div>
    <section v-if="calls.current.status === 'ACTIVE' && calls.ownsCall" aria-label="通话录音">
      <template v-if="calls.current.recordingEnabled && calls.current.recordingAgreed == null">
        <p>是否愿意开启本次通话录音？双方同意后由火山引擎录音，仅双方可回听，保存 7 天。可随时停止，不影响通话。</p>
        <p>录音分析须双方在「聊天授权」中允许云端转写及分析，挂断后再由用户主动发起。</p>
        <div class="call-actions">
          <button class="button" :disabled="calls.busy" @click="calls.chooseRecording(true)">同意录音</button>
          <button class="button button-light" :disabled="calls.busy" @click="calls.chooseRecording(false)">暂不录音</button>
        </div>
      </template>
      <template v-else-if="['OFF', 'PENDING'].includes(calls.current.recordingStatus)">
        <p v-if="calls.current.recordingAgreed">你已同意，等待对方同意后开始录音。</p>
        <button class="text-button" :disabled="calls.busy" @click="calls.chooseRecording(!calls.current.recordingAgreed)">
          {{ calls.current.recordingAgreed ? '撤回本次录音同意' : '开启录音' }}
        </button>
      </template>
      <button v-else-if="['STARTING', 'RECORDING'].includes(calls.current.recordingStatus)" class="text-button"
        :disabled="calls.busy" @click="calls.action('STOP_RECORDING')">停止录音，继续通话</button>
    </section>
    <section v-if="!calls.active && ['FINALIZING', 'READY', 'PARTIAL'].includes(calls.current.recordingStatus)" aria-label="通话结束后分析">
      <template v-if="!analyze">
        <p>是否分析本次通话录音？结果将通过知御官方通告反馈。</p>
        <div class="call-actions">
          <button class="button" @click="analyze = true">是，分析录音</button>
          <button class="button button-light" @click="calls.dismiss">稍后再说</button>
        </div>
        <small>也可稍后从聊天中的通话记录发起。</small>
      </template>
      <ChatCallRecording v-else :key="calls.current.callId" :call="calls.current" start-analysis />
    </section>
  </aside>
</template>

<style scoped>
.call-bar { position:fixed; bottom:18px; right:18px; z-index:30; width:min(340px,calc(100vw - 36px)); padding:14px 16px;
  max-height:calc(100dvh - 48px); overflow:auto;
  color:var(--ink); background:var(--surface); border:1px solid var(--border); border-radius:6px;
  box-shadow:0 5px 22px #1a2b4030; }
.call-heading,.call-actions { display:flex; align-items:center; gap:10px; justify-content:space-between; }
.call-bar p { margin:8px 0; }
.call-bar small { color:var(--muted); }
</style>
