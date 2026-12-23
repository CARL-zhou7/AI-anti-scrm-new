<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminCommunityApi } from '../api/community'
import type { AdminCommunityEntry, PendingContributionView, RankView } from '../api/community'
import { categoryText } from '../api/cases'
import { formatShanghai } from '../utils/time'
import CommunityTypeFilter from '../components/CommunityTypeFilter.vue'

const category = ref('')
const searchText = ref(''), keyword = ref('')
let recordsRequest = 0, rankingRequest = 0
const ranking = ref<RankView[]>([]), rankingAsOf = ref('')
const rankingBusy = ref(true), rankingError = ref('')
const pending = ref<PendingContributionView[]>([])
const pendingBusy = ref(true), pendingError = ref(''), pendingNote = ref('')
const retrying = ref<string | null>(null)
const moderationReasons = ref<Record<string, string>>({})
const sections = [
  ['overview', '概览'], ['cases', '案例管理'], ['proposals', '修改提议'], ['reviews', '评议记录'],
  ['branches', '分支管理'], ['pending', '异常复核'], ['ranking', '热榜'],
] as const
type Section = typeof sections[number][0]
const reviewActionLabels: Record<string, string> = {
  INITIAL: '初始确认', AMEND: '修改评议', FORK: '分支评议', FACT: '事实归纳', ADAPTATION: '教学改编',
}
const recordStatusLabels: Record<string, Record<string, string>> = {
  cases: { VISIBLE: '公开展示', RESTRICTED: '已限制展示' },
  proposals: { QUEUED: '排队处理中', RUNNING: '正在归并', SUCCEEDED: '已归并', FAILED: '归并失败', CANCELLED: '已取消' },
  reviews: { OPEN: '评议中', PASSED: '已通过', REJECTED: '未通过', SUPERSEDED: '已被替代' },
  branches: { DRAFT: '草稿', ACTIVE: '使用中', SUSPENDED: '已暂停' },
}
function caseLabel(title: string | null | undefined, topicId: string) {
  const name = (title ?? '').trim() || '未命名案例'
  return `${name}(#${topicId})`
}
function recordTitle(record: AdminCommunityEntry, value: Section) {
  if (value === 'cases') return caseLabel(record.caseTitle || record.title, record.topicId)
  if (value === 'reviews') {
    const [action, threshold] = record.title.split(' · ')
    const label = reviewActionLabels[action] ?? '案例评议'
    return threshold ? `${label}（通过门槛 ${threshold}）` : label
  }
  if (value === 'proposals') return record.title.replace(/^提议\s*#\s*/, '修改提议 ')
  return record.title
}
function recordCaseLabel(record: AdminCommunityEntry) {
  return caseLabel(record.caseTitle || '未命名案例', record.topicId)
}
function recordStatusText(value: Section, status: string) {
  return recordStatusLabels[value]?.[status] ?? ''
}
function pendingCaseTitle(row: PendingContributionView) {
  return row.caseTitle?.trim() || categoryText(row.category)
}
const section = ref<Section>('overview')
const records = ref<AdminCommunityEntry[]>([]), recordsError = ref(''), recordsBusy = ref(false)
const voteForm = ref({ reviewId: '', voterId: '', reason: '' })
const voteBusy = ref(false), voteMessage = ref('')
async function invalidateVote() {
  if (voteBusy.value) return
  const { reviewId, voterId, reason } = voteForm.value
  if (!/^[1-9]\d*$/.test(voterId) || !reason.trim()) {
    voteMessage.value = '请填写投票人编号和作废理由。'
    return
  }
  voteBusy.value = true
  voteMessage.value = ''
  try {
    await adminCommunityApi.invalidateVote(reviewId, voterId, reason.trim())
    voteForm.value = { reviewId: '', voterId: '', reason: '' }
    voteMessage.value = '已记录作废决定。若原通过结论受影响，相关版本将暂停并重新开票。'
    await selectSection('reviews')
  } catch (cause) { voteMessage.value = cause instanceof Error ? cause.message : '投票作废失败' }
  finally { voteBusy.value = false }
}
async function selectSection(value: Section) {
  const current = ++recordsRequest
  section.value = value
  records.value = []; recordsError.value = ''; recordsBusy.value = false
  if (value === 'overview' || value === 'pending' || value === 'ranking') return
  recordsBusy.value = true
  try {
    const data = await adminCommunityApi.records(value, keyword.value || undefined)
    if (current === recordsRequest) records.value = data
  } catch (cause) {
    if (current === recordsRequest) recordsError.value = cause instanceof Error ? cause.message : '记录读取失败'
  } finally { if (current === recordsRequest) recordsBusy.value = false }
}

async function loadRanking() {
  const current = ++rankingRequest
  rankingBusy.value = true; rankingError.value = ''
  try {
    const page = await adminCommunityApi.ranking({ category: category.value || undefined,
      ...(keyword.value ? { search: keyword.value } : {}) })
    if (current !== rankingRequest) return
    ranking.value = page.items
    rankingAsOf.value = page.asOf
  } catch (cause) {
    if (current !== rankingRequest) return
    ranking.value = []; rankingAsOf.value = ''
    rankingError.value = cause instanceof Error ? cause.message : '加权热榜加载失败，请重试'
  } finally { if (current === rankingRequest) rankingBusy.value = false }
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
function submitSearch() {
  keyword.value = searchText.value.trim()
  void loadRanking()
  void selectSection(section.value)
}
function pendingReason(row: PendingContributionView): string {
  if (row.processingNote) return row.processingNote
  const reasons: Record<string, string> = {
    INPUT_UNSAFE_PENDING: '建议内容需要安全复核，暂未交给 AI 处理。',
    CONTENT_REVIEW_REQUIRED: '疑似违规内容需要人工复核，暂未生成候选。',
    INVALID_MODEL_OUTPUT: 'AI 返回的候选未通过系统校验，尚未生成新的固定版本评议。',
    MODEL_OUTPUT_INVALID: 'AI 返回的内容格式不符合要求，尚未生成新的固定版本评议。',
    MODEL_OUTPUT_EMPTY: 'AI 未返回有效内容，尚未生成新的固定版本评议。',
    MODEL_OUTPUT_UNSAFE: 'AI 返回的候选需要安全复核，尚未生成新的固定版本评议。',
    VERSION_NOT_ADMITTED: '对应的案例版本当前不能进入社区评议，需要先核查案例状态。',
    MERGE_FAILED: 'AI 归并处理失败，提交的建议已保留。',
    AI_MERGE_FAILED: 'AI 归并处理失败，提交的建议已保留。',
  }
  return reasons[row.errorCode ?? ''] ?? '该建议尚未完成归并，需要核查处理情况。'
}
async function retry(row: PendingContributionView) {
  if (retrying.value || !row.retryable) return
  retrying.value = row.contributionId; pendingError.value = ''; pendingNote.value = ''
  try {
    const result = await adminCommunityApi.retry(row.contributionId)
    pendingNote.value = `补充建议 ${result.contributionId} 已重新提交给 AI 归并。生成候选后将进入固定版本评议。`
    await loadPending()
  } catch (cause) {
    pendingError.value = cause instanceof Error ? cause.message : '重新提交归并失败，请重试'
  } finally { retrying.value = null }
}
async function moderate(row: PendingContributionView, decision: 'APPROVE' | 'REJECT') {
  if (retrying.value) return
  const reason = moderationReasons.value[row.contributionId]?.trim()
  if (!reason) { pendingError.value = '请先填写这条建议的人工复核说明。'; return }
  retrying.value = row.contributionId; pendingError.value = ''; pendingNote.value = ''
  try {
    await adminCommunityApi.moderate(row.contributionId, decision, reason)
    pendingNote.value = decision === 'APPROVE' ? `补充建议 ${row.contributionId} 已复核放行，将重新生成候选并交成员投票。` : `补充建议 ${row.contributionId} 已退回，提交者可查看复核原因。`
    await loadPending()
  } catch (cause) { pendingError.value = cause instanceof Error ? cause.message : '复核提交失败，请重试' }
  finally { retrying.value = null }
}
onMounted(() => { void loadRanking(); void loadPending() })
</script>

<template>
  <div class="home-layout case-page" data-testid="admin-community" :aria-busy="rankingBusy">
    <header class="configuration-section case-heading"><h1>志愿者社区管理</h1>
      <nav class="category-filter" aria-label="社区管理分区">
        <button v-for="[value, label] in sections" :key="value" class="chip" :class="{ 'chip-active': section === value }"
          :aria-pressed="section === value" @click="selectSection(value)">{{ label }}</button>
      </nav>
      <p>近 7 天加权热榜：只有已采纳案例参与，统计最近 7 天；独立有效投票人数 45% + 可见评论 25% + 已采纳且仍有效的实质修正/明确补充 30%，每项按全站最大值归一化后加权。点赞仅展示，从不计分。</p>
      <form v-if="section !== 'pending'" class="community-search" @submit.prevent="submitSearch">
        <label>标题或关键词 <input v-model="searchText" type="search" maxlength="120" /></label>
        <button class="button button-light">搜索</button>
      </form>
      <CommunityTypeFilter v-show="section === 'overview' || section === 'ranking'" admin :model-value="category"
        :load-types="adminCommunityApi.caseTypes" @select="selectCategory" />
    </header>

    <section v-if="section !== 'overview' && section !== 'ranking' && section !== 'pending'" class="configuration-section">
      <h2>{{ sections.find(([value]) => section === value)?.[1] }}</h2>
      <p v-if="recordsBusy" role="status">正在读取记录…</p>
      <p v-else-if="recordsError" role="alert">{{ recordsError }} <button class="text-button" @click="selectSection(section)">重新读取</button></p>
      <p v-else-if="!records.length">暂无记录</p>
      <details v-for="record in records" :key="record.id" class="pending-content">
        <summary>
          {{ recordTitle(record, section) }}
          <template v-if="recordStatusText(section, record.status)"> · {{ recordStatusText(section, record.status) }}</template>
          <template v-if="section !== 'cases'"> · {{ recordCaseLabel(record) }}</template>
          · {{ formatShanghai(record.at) }}
        </summary>
        <p v-if="record.detail" class="record-detail">{{ record.detail }}</p>
        <button v-if="section === 'reviews'" class="text-button"
          @click="voteForm = { reviewId: record.id, voterId: '', reason: '' }; voteMessage = ''">作废已确认违规的票</button>
      </details>
      <form v-if="section === 'reviews' && voteForm.reviewId" class="pending-content" @submit.prevent="invalidateVote">
        <h3>作废这条评议的票</h3>
        <label>投票人编号 <input v-model.trim="voteForm.voterId" required inputmode="numeric" /></label>
        <label>作废理由 <input v-model.trim="voteForm.reason" required maxlength="200" /></label>
        <button class="button button-light" :disabled="voteBusy">确认作废</button>
      </form>
      <p v-if="section === 'reviews' && voteMessage" role="status">{{ voteMessage }}</p>
    </section>
    <section v-show="section === 'overview' || section === 'ranking'" class="configuration-section" data-testid="admin-ranking">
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
          <span>{{ row.rank }}</span>
          <span>{{ caseLabel(row.title || categoryText(row.category), row.topicId) }}</span>
          <span>{{ row.participantCount7d }}</span>
          <span>{{ row.commentCount7d }}</span>
          <span>{{ row.adoptedSupplementCount7d }}</span>
          <span>{{ row.likeCount7d }}</span>
          <span class="score">{{ row.score }}</span>
        </div>
      </div>
    </section>

    <section v-show="section === 'overview' || section === 'pending'" class="configuration-section" data-testid="admin-pending">
      <div class="section-heading"><h2>待处理补充与纠错</h2><button class="button button-light" data-testid="admin-pending-refresh" :disabled="pendingBusy || retrying !== null" @click="loadPending">{{ pendingBusy ? '正在读取…' : '刷新待处理建议' }}</button></div>
      <p class="field-help">先核对提交者、原案例与本次建议，再根据处理原因决定是否重新归并。这里展示已脱敏的内容。</p>
      <p v-if="pendingNote" class="success-message" data-testid="admin-pending-note" role="status">{{ pendingNote }}</p>
      <section v-if="pendingError" class="load-error" data-testid="admin-pending-error" role="alert"><p>{{ pendingError }}</p><button class="button button-primary" :disabled="pendingBusy" @click="loadPending">重新读取</button></section>
      <p v-if="pendingBusy && !pending.length" class="loading-state motion-pending" role="status">正在读取待归并补充…</p>
      <p v-if="!pendingBusy && !pendingError && !pending.length" class="field-help" data-testid="admin-pending-empty">当前没有待归并补充。</p>
      <div v-if="pending.length" class="pending-list" data-testid="admin-pending-table">
        <article v-for="row in pending" :key="row.contributionId" class="pending-entry" data-testid="admin-pending-row">
          <header class="pending-heading">
            <h3>补充建议 {{ row.contributionId }}：{{ caseLabel(pendingCaseTitle(row), row.topicId) }}</h3>
            <span class="pending-status" data-testid="admin-pending-status">{{ row.retryable == null ? '详情待加载' : row.retryable ? '待重新归并' : row.errorCode === 'CONTENT_REVIEW_REQUIRED' ? '待内容复核' : row.errorCode === 'INPUT_UNSAFE_PENDING' ? '待安全复核' : '待核查' }}</span>
          </header>
          <dl class="pending-meta">
            <div><dt>提交者</dt><dd data-testid="admin-pending-author">{{ row.authorName || '账号' }}（编号 {{ row.authorId }}）</dd></div>
            <div><dt>对应案例</dt><dd>{{ caseLabel(pendingCaseTitle(row), row.topicId) }}</dd></div>
            <div><dt>提交时间</dt><dd>{{ formatShanghai(row.createdAt) }}</dd></div>
            <div><dt>最近处理时间</dt><dd>{{ formatShanghai(row.updatedAt) }}</dd></div>
          </dl>
          <p v-if="row.sourceCommentId" class="field-help">由提交者本人的讨论 {{ row.sourceCommentId }} 转为补充建议。</p>
          <div class="pending-comparison">
            <section class="pending-content">
              <h4>原案例（社区固定版本）</h4>
              <p v-if="row.caseText" class="pending-text" data-testid="admin-pending-case-text">{{ row.caseText }}</p>
              <p v-else class="field-help">该固定版本的社区内容暂不可用。</p>
            </section>
            <section class="pending-content pending-suggestion">
              <h4>本次补充与纠错内容</h4>
              <p class="pending-text" data-testid="admin-pending-text">{{ row.text ?? '建议正文暂未载入。' }}</p>
            </section>
          </div>
          <section v-if="row.sources?.length" class="pending-sources" data-testid="admin-pending-sources">
            <h4>提交者引用的依据</h4>
            <ul><li v-for="source in row.sources" :key="source.id">{{ source.quote }}</li></ul>
          </section>
          <p v-else class="field-help">{{ row.sources == null ? '引用依据暂未载入。' : '提交者未引用案例中的来源材料。' }}</p>
          <div class="pending-outcome">
            <p data-testid="admin-pending-reason"><strong>处理原因：</strong>{{ pendingReason(row) }}</p>
            <button v-if="row.retryable" class="button button-primary" data-testid="admin-pending-retry" :disabled="retrying !== null" @click="retry(row)">{{ retrying === row.contributionId ? '重新提交中…' : '重新归并' }}</button>
            <p v-else-if="row.errorCode !== 'CONTENT_REVIEW_REQUIRED'" class="field-help" data-testid="admin-pending-unavailable">{{ row.retryable == null ? '建议处理详情暂未载入，请刷新后重试。' : row.errorCode === 'INPUT_UNSAFE_PENDING' ? '原文因安全问题未保留，需请提交者去除隐私后重新提交。' : '当前没有可重试的归并任务，请先核查任务记录。' }}</p>
            <div v-if="row.errorCode === 'CONTENT_REVIEW_REQUIRED'" class="moderation-form">
              <label :for="`moderation-${row.contributionId}`">人工复核说明</label>
              <textarea :id="`moderation-${row.contributionId}`" v-model="moderationReasons[row.contributionId]" maxlength="2000" rows="3" data-testid="admin-moderation-reason" />
              <p class="field-help">普通争议可放行生成候选，仍需成员重新投票；确认违规则说明原因并退回。</p>
              <button class="button button-primary" :disabled="retrying !== null" data-testid="admin-moderation-approve" @click="moderate(row,'APPROVE')">复核放行，生成候选</button>
              <button class="button button-light" :disabled="retrying !== null" data-testid="admin-moderation-reject" @click="moderate(row,'REJECT')">确认违规并退回</button>
            </div>
          </div>
        </article>
      </div>
    </section>
  </div>
</template>

<style scoped>
.record-detail { white-space:pre-wrap; overflow-wrap:anywhere; }
.case-heading { border-top:3px solid var(--navy); background:var(--ice); }
.case-heading p { color:var(--muted); margin:0 0 12px; }
.category-filter { display:flex; flex-wrap:wrap; gap:8px; }
.community-search { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:8px; align-items:end; margin-top:12px; }
.community-search label { display:grid; gap:4px; }
.chip { border:1px solid var(--border); background:var(--surface); border-radius:999px; padding:6px 12px; cursor:pointer; }
.chip-active { background:var(--navy); color:#fff; border-color:var(--navy); }
.section-heading h2 { margin:0; }
.ranking-note { margin:6px 0 12px; }
.score-help { cursor:help; text-decoration:underline dotted; text-underline-offset:3px; }
.admin-table { border:1px solid var(--border); border-radius:4px; overflow-x:auto; background:var(--surface); margin-bottom:8px; }
.admin-row { display:grid; grid-template-columns:0.5fr 1.7fr 0.9fr 0.8fr 0.9fr 1fr 0.8fr; gap:8px; padding:10px 12px; border-top:1px solid var(--border); min-width:860px; align-items:center; }
.admin-head { background:#e2edf4; font-weight:700; color:var(--muted); border-top:0; }
.pending-list { display:grid; gap:20px; margin-top:16px; }
.pending-entry { border:1px solid var(--border); border-radius:4px; padding:20px; }
.pending-heading { display:flex; justify-content:space-between; align-items:center; gap:12px; flex-wrap:wrap; }
.pending-heading h3 { margin:0; font-size:18px; }
.pending-status { color:var(--navy); background:var(--ice); border:1px solid var(--border); padding:4px 10px; border-radius:4px; font-size:13px; }
.pending-meta { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:16px; margin:18px 0; }
.pending-meta dt { color:var(--muted); font-size:13px; margin-bottom:4px; }
.pending-meta dd { margin:0; overflow-wrap:anywhere; }
.pending-comparison { display:grid; grid-template-columns:1fr 1fr; gap:16px; }
.pending-content { min-width:0; padding:16px; background:var(--ice); border:1px solid var(--border); border-radius:4px; }
.pending-suggestion { background:var(--surface); border-top:3px solid var(--navy); }
.pending-content h4, .pending-sources h4 { margin:0 0 10px; font-size:15px; }
.pending-text { margin:0; white-space:pre-wrap; overflow-wrap:anywhere; line-height:1.75; max-height:320px; overflow-y:auto; }
.pending-sources { margin-top:16px; }
.pending-sources ul { margin:0; padding-left:20px; line-height:1.75; }
.pending-outcome { margin-top:16px; padding-top:14px; border-top:1px solid var(--border); }
.pending-outcome p { margin:0 0 12px; line-height:1.65; }
.moderation-form label { display:block; font-weight:700; margin-bottom:8px; }
.moderation-form textarea { width:100%; box-sizing:border-box; }
.moderation-form button { margin:4px 8px 0 0; }
@media (max-width:760px) {
  .pending-meta { grid-template-columns:repeat(2,minmax(0,1fr)); }
  .pending-comparison { grid-template-columns:1fr; }
  .pending-entry { padding:14px; }
}
.score { font-weight:700; font-variant-numeric:tabular-nums; }
</style>
