<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { personalHomeApi } from '../api/personalHome'
import { historyApi } from '../api/history'
import { ApiError } from '../api/http'
import type { HistoryDetail, FundFlow } from '../api/types'
import { isNewDetailOpening } from '../utils/detailOpening'
import { formatShanghai } from '../utils/time'
import HistoryConfiguration from '../components/history/HistoryConfiguration.vue'
import HistoryRounds from '../components/history/HistoryRounds.vue'
import RiskChart from '../components/report/RiskChart.vue'
import VideoPanel from '../components/report/VideoPanel.vue'
import { useAuthStore } from '../stores/auth'

const route = useRoute(), detail = ref<HistoryDetail | null>(null), loading = ref(true), error = ref('')
const auth = useAuthStore()
const router = useRouter()
const deleting = ref(false), deleteError = ref('')
const profileDetails = ref<HTMLElement | null>(null)
const accountId = computed(() => auth.account?.id ?? '')
// The history page reuses the same VideoPanel and read-only video projection as the summary page: entering it never
// starts a generation, it only displays whatever already exists for this account's session.
const video = computed(() => detail.value?.video ?? null)
const videoEligible = computed(() => detail.value?.status === 'FINISHED' && auth.account?.role !== 'ADMIN')
const statuses = { RUNNING: '进行中', FINISHED: '已结束', INTERRUPTED: '已中断' }
const riskPoints = computed(() => detail.value?.rounds.flatMap(r => r.analysis ? [{ roundNo: r.roundNo, score: r.analysis.riskScore }] : []) ?? [])
const purposes: Record<FundFlow['purpose'], string> = { INITIAL_PAYMENT: '首笔付款', ADDITIONAL_PAYMENT: '追加付款', INVESTMENT_PAYMENT: '投资款', EXTRA_FEE_PAYMENT: '额外费用', LOAN_TRANSFER: '借款转账', OTHER_PAYMENT: '其他付款', REFUND: '实际返款', REWARD: '独立报酬', RESERVE_RELEASE: '预留释放' }
let version = 0
async function load(recordVisit = false) {
  const current = ++version
  loading.value = true; error.value = ''; detail.value = null
  deleting.value = false; deleteError.value = ''
  try {
    const result = await (recordVisit ? historyApi.visit : historyApi.detail)(String(route.params.id))
    if (current === version) detail.value = result
  } catch (cause) {
    if (current === version) error.value = cause instanceof ApiError && cause.status === 404 ? '记录不存在或不可访问'
      : cause instanceof Error ? cause.message : '历史详情加载失败，请重试'
  } finally { if (current === version) loading.value = false }
}
watch(() => route.params.id, () => { void load(isNewDetailOpening(route.path)) }, { immediate: true })
// A different account must never keep showing the previous account's detail or video; reload for the new session.
watch(accountId, (next, previous) => {
  if (next === previous) return
  if (next) void load()
  else { version++; detail.value = null }
})
onUnmounted(() => { version++ })

async function removeSession() {
  if (!detail.value || !window.confirm('将此会话移入回收站？关联视频会一起隐藏，旧分享链接会失效。')) return
  const current = version
  deleting.value = true; deleteError.value = ''
  try {
    await personalHomeApi.remove('SESSION', detail.value.sessionId)
    if (current === version) void router.push('/me?kind=TRASH')
  } catch (cause) {
    if (current === version) deleteError.value = cause instanceof Error ? cause.message : '删除失败，请重试'
  } finally {
    if (current === version) deleting.value = false
  }
}

function showProfileDetails() {
  profileDetails.value?.focus({ preventScroll: true })
  profileDetails.value?.scrollIntoView({ block: 'start' })
}
</script>

<template>
  <div class="home-layout history-detail" data-testid="history-detail" :aria-busy="loading">
    <nav class="history-links" aria-label="历史详情导航">
      <RouterLink class="button button-light" to="/history" data-testid="history-back">返回个人历史</RouterLink>
      <RouterLink class="button button-light" to="/me">个人主页</RouterLink>
    </nav>
    <p v-if="loading" class="loading-state motion-pending" role="status" data-testid="history-detail-loading">正在读取历史详情…</p>
    <section v-else-if="error" class="load-error" role="alert" data-testid="history-detail-error"><h1>{{ error }}</h1><button class="button button-primary" @click="load(true)">重新读取</button></section>
    <template v-else-if="detail">
      <header class="configuration-section"><span class="eyebrow">历史记录 · {{ detail.status === 'INTERRUPTED' && detail.report ? '正常结束' : statuses[detail.status] }}</span><h1>{{ detail.configuration.scenario.name }}</h1><p>开始时间：{{ formatShanghai(detail.startedAt) }}（北京时间）</p><p v-if="detail.endedAt">结束时间：{{ formatShanghai(detail.endedAt) }}</p></header>
      <p v-if="detail.status === 'INTERRUPTED' && detail.report">{{ detail.interruption?.message }}；未形成受骗或识破结论。</p>
      <div class="history-links">
        <RouterLink v-if="video" class="button button-light" :to="`/me/videos/${video.videoId}`">打开视频详情</RouterLink>
        <button v-if="detail.status !== 'RUNNING'" class="button button-light" :disabled="deleting" @click="removeSession">删除会话</button>
        <p v-if="deleteError" role="alert">{{ deleteError }}</p>
      </div>
      <VideoPanel v-if="detail.status === 'FINISHED'" :video="video" :session-id="detail.sessionId"
        :eligible="videoEligible" :account-id="accountId" />
      <div class="history-detail-grid">
        <aside class="configuration-section history-overview" aria-labelledby="history-overview-heading" data-testid="history-profile-summary">
          <h2 id="history-overview-heading">当时画像</h2>
          <ul class="profile-summaries">
            <li v-for="{ role, profile } in [{ role: '骗子', profile: detail.configuration.scammer }, { role: '受害者', profile: detail.configuration.victim }]" :key="role">
              <img :src="profile.avatar.url" alt="" width="48" height="48" />
              <div><small>{{ role }}</small><strong>{{ profile.name }}</strong><small>{{ profile.age }} 岁 · {{ profile.gender }}</small></div>
            </li>
          </ul>
          <button type="button" class="button button-light" aria-controls="history-profile-details" @click="showProfileDetails">查看详情 <span aria-hidden="true">↓</span></button>
        </aside>
        <div class="history-evidence">
      <section v-if="detail.status === 'FINISHED' && detail.outcome" class="configuration-section" data-testid="history-detail-outcome"><h2>{{ detail.outcome.displayText }}</h2><p>{{ detail.outcome.reason }}</p><p v-if="detail.outcome.finalTrustScore != null" data-testid="history-final-trust">最终受骗倾向分：{{ detail.outcome.finalTrustScore }}</p></section>
      <section v-if="detail.status === 'INTERRUPTED' && detail.interruption" class="configuration-section" data-testid="history-detail-interruption"><h2>{{ detail.interruption.code === 'FUNDS_EXHAUSTED' || detail.interruption.code === 'CHARACTER_EXIT' ? '本次演绎提前终止' : '本次演绎已中断' }}</h2><p>{{ detail.interruption.message }}</p></section>
      <HistoryRounds :rounds="detail.rounds" :ruleset-version="detail.rulesetVersion" />
      <div data-testid="history-detail-risk"><RiskChart :points="riskPoints" /></div>
      <section class="configuration-section" data-testid="history-funds">
        <h2>本场资金</h2>
        <p v-if="!detail.funds?.fundsRecorded">未记录</p>
        <dl v-else>
          <dt>初始可动用资金</dt><dd>{{ detail.funds.initialAvailableYuan == null ? '未记录' : `${detail.funds.initialAvailableYuan}元` }}</dd>
          <dt>可动用余额</dt><dd>{{ detail.funds.availableBalanceYuan == null ? '未记录' : `${detail.funds.availableBalanceYuan}元` }}</dd>
          <dt>累计支付</dt><dd>{{ detail.funds.totalPaidYuan == null ? '未记录' : `${detail.funds.totalPaidYuan}元` }}</dd>
          <template v-if="detail.funds.totalRewardedYuan != null"><dt>独立报酬</dt><dd>{{ detail.funds.totalRewardedYuan }}元</dd></template>
          <dt>累计返款</dt><dd>{{ detail.funds.totalRefundedYuan == null ? '未记录' : `${detail.funds.totalRefundedYuan}元` }}</dd>
          <dt>实际亏损</dt><dd>{{ detail.funds.actualLossYuan == null ? '未记录' : `${detail.funds.actualLossYuan}元` }}</dd>
          <dt>追加次数</dt><dd>{{ detail.funds.additionalPaymentCount == null ? '未记录' : `${detail.funds.additionalPaymentCount}次` }}</dd>
          <template v-if="detail.funds.generalReserveTotalYuan != null">
            <dt>普通预留总额</dt><dd>{{ detail.funds.generalReserveTotalYuan }}元</dd>
            <dt>普通预留剩余</dt><dd>{{ detail.funds.generalReserveRemainingYuan }}元</dd>
            <dt>应急预留总额</dt><dd>{{ detail.funds.emergencyReserveTotalYuan }}元</dd>
            <dt>应急预留剩余</dt><dd>{{ detail.funds.emergencyReserveRemainingYuan }}元</dd>
          </template>
          <dt>预留释放</dt><dd>{{ detail.funds.reserveReleasedYuan == null ? '未记录' : `${detail.funds.reserveReleasedYuan}元` }}</dd>
        </dl>
        <template v-if="detail.funds?.fundsRecorded">
          <h3>逐笔资金流水</h3>
          <p v-if="!detail.funds.flows?.length" data-testid="history-funds-empty">暂无资金流水</p>
          <ol v-else class="fund-flows" aria-label="按发生顺序排列的资金流水">
            <li v-for="flow in detail.funds.flows" :key="flow.sequenceNo" data-testid="history-fund-flow">
              <div><strong>第{{ flow.roundNo }}轮 · {{ purposes[flow.purpose] }}</strong><span>{{ flow.amountYuan }}元</span></div>
              <p>发生后余额：{{ flow.balanceAfterYuan }}元</p><p v-if="flow.reason">{{ flow.reason }}</p>
              <time :datetime="flow.occurredAt">{{ formatShanghai(flow.occurredAt) }}</time>
            </li>
          </ol>
        </template>
      </section>
        </div>
      </div>
      <section id="history-profile-details" ref="profileDetails" class="configuration-section profile-details" tabindex="-1"
        aria-labelledby="history-configuration-heading" data-testid="history-configuration">
        <h2 id="history-configuration-heading">当时配置 · {{ detail.configuration.scenario.name }}</h2>
        <HistoryConfiguration :configuration="detail.configuration" />
      </section>
      <section class="configuration-section" data-testid="history-detail-report">
        <h2>复盘报告</h2>
        <p v-if="!detail.report && detail.status === 'INTERRUPTED'">不生成正式复盘</p>
        <p v-else-if="detail.status === 'RUNNING'">演绎进行中，正式结束后生成复盘报告。</p>
        <p v-else-if="!detail.report" role="alert">报告状态异常，请稍后重试</p>
        <RouterLink v-else-if="detail.report.status === 'SUCCEEDED'" class="button button-primary" :to="`/simulations/${detail.sessionId}/report`" data-testid="history-report-link">已完成 · 查看复盘报告</RouterLink>
        <template v-else-if="detail.report.status === 'FAILED'"><p>生成失败：{{ detail.report.error?.message }}</p><RouterLink class="button button-light" :to="`/simulations/${detail.sessionId}/report`" data-testid="history-report-retry-link">进入报告页重试</RouterLink></template>
        <p v-else role="status">生成中，可稍后重新读取此记录。</p>
      </section>
    </template>
  </div>
</template>

<style scoped>
.history-detail :deep(.configuration-section) { padding: 28px; margin-bottom: 24px; background: white; border: 1px solid var(--border); border-radius: 4px; }
.history-detail { min-width: 0; }
.history-detail-grid { display:grid; grid-template-columns:minmax(0,1fr) minmax(245px,310px); grid-template-areas:'evidence overview'; gap:20px; align-items:start; }
.history-evidence { grid-area:evidence; min-width:0; }
.history-detail .history-overview { grid-area:overview; margin-bottom:0; }
.profile-summaries { display:grid; gap:12px; list-style:none; margin:0 0 16px; padding:0; }
.profile-summaries li { display:flex; align-items:center; gap:12px; padding:8px; border:1px solid var(--border); border-radius:4px; }
.profile-summaries img { flex:none; object-fit:cover; border-radius:4px; background:var(--ice); }
.profile-summaries strong,.profile-summaries small { display:block; overflow-wrap:anywhere; }
.profile-summaries small { color:var(--muted); font-size:12px; }
.profile-details { scroll-margin-top:16px; }
.profile-details:focus-visible { outline:3px solid #3978b8; outline-offset:3px; }
@media(max-width:880px) { .history-detail-grid { grid-template-columns:minmax(0,1fr); grid-template-areas:'overview' 'evidence'; } }
.history-detail > header.configuration-section { border-top:3px solid var(--navy); background:var(--ice); }
.fund-flows { margin: 0; padding-left: 1.5rem; }
.fund-flows li { padding: .75rem 0; overflow-wrap: anywhere; border-top: 1px solid var(--border); }
.fund-flows li > div { display: flex; flex-wrap: wrap; justify-content: space-between; gap: .5rem 1rem; }
.fund-flows p { margin: .25rem 0; }
.fund-flows time { color: var(--muted); font-size: .85rem; }
.history-links { display:flex; flex-wrap:wrap; gap:8px; margin-bottom:1rem; }
.history-detail p { white-space: pre-wrap; overflow-wrap: anywhere; }
.history-detail :deep(dd) { overflow-wrap: anywhere; white-space: pre-wrap; }
@media (max-width: 700px) { .history-detail :deep(.configuration-section) { padding: 20px; } }
</style>
