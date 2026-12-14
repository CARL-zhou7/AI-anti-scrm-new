<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminCommunityApi, contributionStatusText } from '../api/community'
import type { PendingContributionView, RankView } from '../api/community'
import { categories, categoryText } from '../api/cases'
import { formatShanghai } from '../utils/time'

const category = ref('')
const ranking = ref<RankView[]>([]), rankingAsOf = ref('')
const rankingBusy = ref(true), rankingError = ref('')
const pending = ref<PendingContributionView[]>([])
const pendingBusy = ref(true), pendingError = ref(''), pendingNote = ref('')
const retrying = ref<string | null>(null)

async function loadRanking() {
  rankingBusy.value = true; rankingError.value = ''
  try {
    const page = await adminCommunityApi.ranking({ category: category.value || undefined })
    ranking.value = page.items
    rankingAsOf.value = page.asOf
  } catch (cause) {
    ranking.value = []; rankingAsOf.value = ''
    rankingError.value = cause instanceof Error ? cause.message : '加权热榜加载失败，请重试'
  } finally { rankingBusy.value = false }
}
async function loadPending() {
  pendingBusy.value = true; pendingError.value = ''
  try {
    const rows = await adminCommunityApi.pending()
    pending.value = Array.isArray(rows) ? rows : []
  } catch (cause) {
    pendingError.value = cause instanceof Error ? cause.message : '待归并补充加载失败，请重试'
  } finally { pendingBusy.value = false }
}
function selectCategory(value: string) { category.value = value; void loadRanking() }
async function retry(row: PendingContributionView) {
  if (retrying.value) return
  retrying.value = row.contributionId; pendingError.value = ''; pendingNote.value = ''
  try {
    const result = await adminCommunityApi.retry(row.contributionId)
    pendingNote.value = `补充 ${result.contributionId} 已重新提交归并，状态：${result.status} · ${contributionStatusText(result.status)}。`
    await loadPending()
  } catch (cause) {
    pendingError.value = cause instanceof Error ? cause.message : '重新提交归并失败，请重试'
  } finally { retrying.value = null }
}
onMounted(() => { void loadRanking(); void loadPending() })
</script>

<template>
  <div class="home-layout case-page" data-testid="admin-community" :aria-busy="rankingBusy">
    <header class="configuration-section case-heading"><span class="eyebrow">后台查看</span><h1>社区加权热榜与待归并补充</h1>
      <p>近 7 天加权热榜：只有已采纳案例参与，统计最近 7 天；独立有效投票人数 45% + 可见评论 25% + 已采纳且仍有效的实质修正/明确补充 30%，每项按全站最大值归一化后加权。点赞仅展示，从不计分。</p>
      <div class="category-filter" role="group" aria-label="按类型筛选热榜">
        <button class="chip" :class="{ 'chip-active': category === '' }" @click="selectCategory('')">全部</button>
        <button v-for="item in categories" :key="item.value" class="chip" :class="{ 'chip-active': category === item.value }" @click="selectCategory(item.value)">{{ item.label }}</button>
      </div>
    </header>

    <section class="configuration-section" data-testid="admin-ranking">
      <div class="section-heading">
        <h2>近 7 天加权热榜</h2>
        <span v-if="rankingAsOf" class="quiet-label">数据截至 {{ formatShanghai(rankingAsOf) }}</span>
      </div>
      <p class="field-help ranking-note" data-testid="admin-ranking-note">独立有效投票人数 45% + 可见评论 25% + 已采纳且仍有效的实质修正/明确补充 30%，按全站最大值归一化后加权，满分 100 分；点赞仅展示，从不计分。</p>
      <p v-if="rankingBusy && !ranking.length" class="loading-state motion-pending" role="status">正在读取加权热榜…</p>
      <section v-if="rankingError" class="load-error" data-testid="admin-ranking-error" role="alert"><p>{{ rankingError }}</p><button class="button button-primary" :disabled="rankingBusy" @click="loadRanking">重新读取</button></section>
      <p v-if="!rankingBusy && !rankingError && !ranking.length" class="field-help" data-testid="admin-ranking-empty">当前类型最近 7 天没有已采纳案例进入热榜。</p>
      <div v-if="ranking.length" class="admin-table" data-testid="admin-community-table">
        <div class="admin-row admin-head" aria-hidden="true"><span>名次</span><span>案例</span><span>独立投票</span><span>评论</span><span>采纳补充</span><span>点赞(不计分)</span><span class="score-help" data-testid="admin-score-help" title="总分（满分 100 分）= 独立有效投票人数 45% + 可见评论 25% + 已采纳且仍有效的实质修正/明确补充 30%；每项先按全站该指标的最大值归一化（0~1），加权后乘以 100。点赞仅展示，从不计分。">总分</span></div>
        <div v-for="row in ranking" :key="row.topicId" class="admin-row" data-testid="admin-community-row">
          <span>#{{ row.rank }}</span>
          <span>#{{ row.topicId }} · {{ categoryText(row.category) }}</span>
          <span>{{ row.participantCount7d }}</span>
          <span>{{ row.commentCount7d }}</span>
          <span>{{ row.adoptedSupplementCount7d }}</span>
          <span>{{ row.likeCount7d }}</span>
          <span class="score">{{ row.score }}</span>
        </div>
      </div>
    </section>

    <section class="configuration-section" data-testid="admin-pending">
      <div class="section-heading"><h2>待归并补充</h2><button class="button button-light" data-testid="admin-pending-refresh" :disabled="pendingBusy || retrying !== null" @click="loadPending">{{ pendingBusy ? '正在读取…' : '刷新待归并补充' }}</button></div>
      <p class="field-help">AI 归并反复失败时补充会停留在 QUEUED（任务 FAILED），志愿者看到「AI 归并待处理」，可由管理员在此重试。SUCCEEDED 但没有出现新评议，表示 AI 未找到可归并的具体新增材料。</p>
      <p v-if="pendingNote" class="success-message" data-testid="admin-pending-note" role="status">{{ pendingNote }}</p>
      <section v-if="pendingError" class="load-error" data-testid="admin-pending-error" role="alert"><p>{{ pendingError }}</p><button class="button button-primary" :disabled="pendingBusy" @click="loadPending">重新读取</button></section>
      <p v-if="pendingBusy && !pending.length" class="loading-state motion-pending" role="status">正在读取待归并补充…</p>
      <p v-if="!pendingBusy && !pendingError && !pending.length" class="field-help" data-testid="admin-pending-empty">当前没有待归并补充。</p>
      <div v-if="pending.length" class="admin-table pending-table" data-testid="admin-pending-table">
        <div class="admin-row pending-row admin-head" aria-hidden="true"><span>补充编号</span><span>案例</span><span>提交者</span><span>状态</span><span>错误码</span><span>更新时间</span><span>操作</span></div>
        <div v-for="row in pending" :key="row.contributionId" class="admin-row pending-row" data-testid="admin-pending-row">
          <span>#{{ row.contributionId }}</span>
          <span>#{{ row.topicId }} · v{{ row.versionId }}</span>
          <span>{{ row.authorId }}</span>
          <span>{{ row.status }} · {{ contributionStatusText(row.status) }}</span>
          <span>{{ row.errorCode ?? '—' }}</span>
          <span>{{ formatShanghai(row.updatedAt) }}</span>
          <span><button class="button button-primary" data-testid="admin-pending-retry" :disabled="retrying !== null" @click="retry(row)">{{ retrying === row.contributionId ? '重新提交中…' : '重新归并' }}</button></span>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.case-heading { border-top:3px solid var(--navy); background:var(--ice); }
.case-heading p { color:var(--muted); margin:0 0 12px; }
.category-filter { display:flex; flex-wrap:wrap; gap:8px; }
.chip { border:1px solid var(--border); background:var(--surface); border-radius:999px; padding:6px 12px; cursor:pointer; }
.chip-active { background:var(--navy); color:#fff; border-color:var(--navy); }
.section-heading h2 { margin:0; }
.ranking-note { margin:6px 0 12px; }
.score-help { cursor:help; text-decoration:underline dotted; text-underline-offset:3px; }
.admin-table { border:1px solid var(--border); border-radius:4px; overflow-x:auto; background:var(--surface); margin-bottom:8px; }
.admin-row { display:grid; grid-template-columns:0.5fr 1.7fr 0.9fr 0.8fr 0.9fr 1fr 0.8fr; gap:8px; padding:10px 12px; border-top:1px solid var(--border); min-width:860px; align-items:center; }
.admin-head { background:#e2edf4; font-weight:700; color:var(--muted); border-top:0; }
.pending-row { grid-template-columns:0.8fr 1.4fr 0.9fr 1.5fr 1fr 1.3fr 1fr; }
.score { font-weight:700; font-variant-numeric:tabular-nums; }
</style>
