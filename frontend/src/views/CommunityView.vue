<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { communityApi } from '../api/community'
import type { CommunityCase, CommunityOutcomeGroup, RankView } from '../api/community'
import { categories, categoryText } from '../api/cases'
import { formatShanghai } from '../utils/time'
import CommunityNotices from '../components/CommunityNotices.vue'

const items = ref<CommunityCase[]>([]), cursor = ref<string | null>(null), hasMore = ref(false)
const busy = ref(true), error = ref('')
const ranking = ref<RankView[]>([]), rankingAsOf = ref('')
const rankingBusy = ref(true), rankingError = ref('')
const groups = ref<CommunityOutcomeGroup[]>([])
const queryText = ref(''), submittedSearch = ref(''), categoryFilter = ref(''), feedFilter = ref('ALL')
const filters = [
  ['ALL', '全部'], ['HOT', '热门'], ['LATEST', '最新'], ['NEEDS_WORK', '待完善'],
  ['TO_VOTE', '待投票'], ['PARTICIPATED', '我参与的'],
] as const
const selectedTopicId = ref('')
const groupsBusy = ref(true), groupsError = ref('')
let feedRequest = 0
const visibleGroups = computed(() => selectedTopicId.value
  ? groups.value.filter(group => group.topicId === selectedTopicId.value)
  : groups.value.filter(group => group.outcomes.length > 0 && !items.value.some(item => item.topicId === group.topicId)))
const outcomesByTopic = computed(() => new Map(groups.value.map(group => [group.topicId, group.outcomes])))

async function loadGroups() {
  groupsBusy.value = true
  groupsError.value = ''
  try {
    groups.value = await communityApi.outcomeGroups()
  } catch (cause) {
    groupsError.value = cause instanceof Error ? cause.message : '保留结果加载失败，请重试'
  } finally {
    groupsBusy.value = false
  }
}

async function load(more = false) {
  const request = ++feedRequest
  busy.value = true; error.value = ''
  try {
    const page = await communityApi.list(categoryFilter.value || undefined, more && cursor.value ? cursor.value : undefined,
      submittedSearch.value || undefined, feedFilter.value === 'HOT' ? 'ALL' : feedFilter.value)
    if (request !== feedRequest) return
    items.value = more ? [...items.value, ...page.items] : page.items
    cursor.value = page.nextCursor ?? null
    hasMore.value = Boolean(page.nextCursor)
  } catch (cause) {
    if (request === feedRequest) error.value = cause instanceof Error ? cause.message : '社区内容加载失败，请重试'
  } finally { if (request === feedRequest) busy.value = false }
}

function selectFeed(filter: string) {
  const changed = feedFilter.value !== filter
  selectedTopicId.value = ''
  feedFilter.value = filter
  if (filter !== 'HOT' && changed) void load()
}

// 热榜与主列表分别加载：热榜失败只显示行内提示，不影响列表与分页。
async function loadRanking() {
  rankingBusy.value = true; rankingError.value = ''
  try {
    const page = await communityApi.ranking({ category: undefined })
    ranking.value = page.items
    rankingAsOf.value = page.asOf
  } catch (cause) {
    ranking.value = []; rankingAsOf.value = ''
    rankingError.value = cause instanceof Error ? cause.message : '加权热榜加载失败，请重试'
  } finally { rankingBusy.value = false }
}

onMounted(() => { void load(); void loadRanking(); void loadGroups() })
</script>

<template>
  <div class="home-layout case-page" data-testid="community" :aria-busy="busy">
    <CommunityNotices />
    <header class="configuration-section case-heading"><h1>志愿者社区</h1>
      <nav class="category-filter" aria-label="我的社区">
        <RouterLink to="/cases/new" class="button button-primary">提交案例</RouterLink>
        <RouterLink to="/cases" class="button button-light">我的投稿</RouterLink>
        <button class="button button-light" @click="selectFeed('TO_VOTE')">待我投票</button>
        <RouterLink to="/me?kind=CONTRIBUTION" class="button button-light">我的提议</RouterLink>
        <RouterLink to="/me?kind=REVIEW" class="button button-light">我的贡献</RouterLink>
      </nav>
      <form class="category-filter feed-search" @submit.prevent="submittedSearch = queryText.trim(); if (feedFilter === 'HOT') feedFilter = 'ALL'; load()">
        <label>标题或关键词 <input v-model="queryText" maxlength="120" /></label>
        <label>诈骗类型 <select v-model="categoryFilter" @change="if (feedFilter === 'HOT') feedFilter = 'ALL'; load()">
          <option value="">全部类型</option>
          <option v-for="type in categories" :key="type.value" :value="type.value">{{ type.label }}</option>
        </select></label>
        <button class="button button-light">搜索</button>
      </form>
      <div class="category-filter" role="group" aria-label="按原案例筛选">
        <button v-for="[value, label] in filters" :key="value" class="chip" :class="{ 'chip-active': !selectedTopicId && feedFilter === value }"
          type="button" :aria-pressed="!selectedTopicId && feedFilter === value" :data-testid="value === 'ALL' ? 'community-category-all' : undefined"
          @click="selectFeed(value)">{{ label }}</button>
        <button v-for="group in groups" :key="group.topicId" class="chip"
          :class="{ 'chip-active': selectedTopicId === group.topicId }" type="button"
          :aria-pressed="selectedTopicId === group.topicId" data-testid="community-case-filter"
          @click="selectedTopicId = group.topicId">{{ group.title }}</button>
      </div>
    </header>

    <section class="configuration-section ranking-section" data-testid="community-ranking-section">
      <div class="section-heading">
        <h2>近 7 天加权热榜</h2>
        <span v-if="rankingAsOf" class="quiet-label">数据截至 {{ formatShanghai(rankingAsOf) }}</span>
      </div>
      <p class="field-help ranking-note" data-testid="community-ranking-note">加权规则：只有已采纳案例参与，统计最近 7 天；独立有效投票人数 45% + 可见评论 25% + 已采纳且仍有效的实质修正/明确补充 30%，每项按全站最大值归一化后加权，满分 100 分。点赞仅展示，从不计分。</p>
      <p v-if="rankingBusy && !ranking.length" class="field-help motion-pending" data-testid="community-ranking-loading" role="status">正在读取加权热榜…</p>
      <p v-if="rankingError" class="ranking-load-error" data-testid="community-ranking-error" role="alert">
        热榜加载失败：{{ rankingError }} <button class="text-button" :disabled="rankingBusy" @click="loadRanking">重新读取热榜</button>
      </p>
      <p v-if="!rankingBusy && !rankingError && !ranking.length" class="field-help" data-testid="community-ranking-empty">当前类型最近 7 天还没有进入热榜的已采纳案例。</p>
      <div v-if="ranking.length" class="ranking-table" data-testid="community-ranking">
        <div class="ranking-row ranking-head" aria-hidden="true"><span>名次</span><span>案例</span><span>独立投票</span><span>评论</span><span>采纳补充</span><span>点赞(不计分)</span><span class="score-help" data-testid="community-score-help" title="总分（满分 100 分）= 独立有效投票人数 45% + 可见评论 25% + 已采纳且仍有效的实质修正/明确补充 30%；每项先按全站该指标的最大值归一化（0~1），加权后乘以 100。点赞仅展示，从不计分。">总分</span></div>
        <RouterLink v-for="row in ranking" :key="row.topicId" :to="`/community/cases/${row.topicId}`" class="ranking-row ranking-item" data-testid="community-ranking-row">
          <span>#{{ row.rank }}</span>
          <span>{{ categoryText(row.category) }}</span>
          <span>{{ row.participantCount7d }}</span>
          <span>{{ row.commentCount7d }}</span>
          <span>{{ row.adoptedSupplementCount7d }}</span>
          <span>{{ row.likeCount7d }}</span>
          <span class="ranking-score">{{ row.score }}</span>
        </RouterLink>
      </div>
    </section>

    <p v-if="groupsBusy" class="field-help" role="status">正在读取保留结果…</p>
    <p v-else-if="groupsError" class="load-error" role="alert" data-testid="community-outcomes-error">
      {{ groupsError }} <button class="text-button" type="button" @click="loadGroups">重新读取保留结果</button>
    </p>
    <section v-for="group in visibleGroups" :key="group.topicId" class="configuration-section"
      data-testid="community-outcome-group">
      <div class="section-heading">
        <h2>{{ group.title }}</h2>
        <RouterLink :to="`/community/cases/${group.topicId}`">查看原案讨论</RouterLink>
      </div>
      <ul v-if="group.outcomes.length" class="community-list">
        <li v-for="outcome in group.outcomes" :key="outcome.reviewId" class="community-card"
          data-testid="community-outcome">{{ outcome.title }}</li>
      </ul>
      <p v-else class="field-help" data-testid="community-outcomes-empty">这个案例目前没有保留结果。</p>
    </section>

    <template v-if="!selectedTopicId && feedFilter !== 'HOT'">
    <p v-if="busy && !items.length" class="loading-state motion-pending" data-testid="community-loading" role="status">正在读取社区内容…</p>
    <section v-if="error" class="load-error" data-testid="community-error" role="alert">
      <p>{{ error }}</p><button class="button button-primary" data-testid="community-retry" :disabled="busy" @click="load(items.length > 0)">重新读取</button>
    </section>
    <section v-if="!busy && !error && !items.length" class="configuration-section" data-testid="community-empty">
      <h2>暂时没有进入社区的案例</h2><p class="field-help">只有当前有效修订通过检查、完整度达到三星并完成脱敏后才会出现在这里。</p>
    </section>
    <ul v-if="items.length" class="community-list" data-testid="community-list">
      <li v-for="item in items" :key="item.topicId">
        <article class="configuration-section community-card">
          <RouterLink :to="`/community/cases/${item.topicId}`" class="community-card-link" data-testid="community-item">
          <span class="eyebrow">{{ categoryText(item.category) }} · ★{{ item.stars ?? '—' }}</span>
          <h2>{{ item.stats?.title ?? categoryText(item.category) }}</h2>
          <p v-if="item.published" class="field-help">已更新为评议 #{{ item.published.reviewId }} 通过的版本</p>
          <p class="community-summary">{{ (item.published?.text ?? item.text).slice(0, 80) }}{{ (item.published?.text ?? item.text).length > 80 ? '…' : '' }}</p>
          <p v-if="item.unsourced" class="unsourced-note" data-testid="community-unsourced"><strong class="unsourced-badge">无来源</strong> 未核实事实，仅社区讨论</p>
          <p v-if="item.stats" class="field-help">{{ item.stats.participantCount }} 人参与 · {{ item.stats.commentCount }} 条评论 ·
            {{ item.stats.proposalCount }} 项提议 · {{ item.stats.branchCount }} 个分支 · {{ item.stats.adaptationCount }} 个版本可交接演绎 ·
            {{ formatShanghai(item.stats.updatedAt) }} 更新</p>
          <p v-else class="field-help">固定版本 {{ item.versionId }} · 已脱敏来源 {{ item.sources.length }} 条</p>
          </RouterLink>
          <ul v-if="outcomesByTopic.get(item.topicId)?.length" class="retained-list">
            <li v-for="outcome in outcomesByTopic.get(item.topicId)" :key="outcome.reviewId">
              <RouterLink :to="{ path: `/community/cases/${item.topicId}`, query: { review: outcome.reviewId } }">{{ outcome.title }}</RouterLink>
            </li>
          </ul>
        </article>
      </li>
    </ul>
    <button v-if="hasMore && !error" class="button button-light" data-testid="community-more" :disabled="busy" :aria-busy="busy" @click="load(true)">{{ busy ? '正在读取…' : '加载更多' }}</button>
    </template>
  </div>
</template>

<style scoped>
.case-heading { border-top:3px solid var(--navy); background:var(--ice); }
.case-heading h1 { margin-bottom:8px; }
.case-heading p { color:var(--muted); margin:0 0 12px; }
.category-filter { display:flex; flex-wrap:wrap; gap:8px; }
.feed-search { margin:16px 0; align-items:center; }
.chip { border:1px solid var(--border); background:var(--surface); border-radius:999px; padding:6px 12px; cursor:pointer; }
.chip-active { background:var(--navy); color:#fff; border-color:var(--navy); }
.ranking-section { border-top:3px solid #486e8b; }
.ranking-note { margin:6px 0 12px; }
.ranking-load-error { border-left:4px solid #c79a45; background:#fdf7e8; color:#5a4a2a; padding:8px 12px; font-size:13px; margin:8px 0; }
.ranking-load-error .text-button { color:#254e70; }
.ranking-table { border:1px solid var(--border); border-radius:4px; overflow-x:auto; background:var(--surface); }
.ranking-row { display:grid; grid-template-columns:0.5fr 1.7fr 0.9fr 0.8fr 0.9fr 1fr 0.8fr; gap:8px; padding:9px 12px; border-top:1px solid var(--border); align-items:center; min-width:780px; }
.ranking-head { background:#e2edf4; color:var(--muted); font-size:13px; font-weight:700; border-top:0; }
.score-help { cursor:help; text-decoration:underline dotted; text-underline-offset:3px; }
.ranking-item { color:inherit; }
.ranking-item:hover,.ranking-item:focus-visible { background:#eaf4fb; outline-offset:-3px; }
.ranking-score { font-weight:700; font-variant-numeric:tabular-nums; }
.community-list { list-style:none; margin:0 0 16px; padding:0; display:grid; gap:12px; }
.community-card { display:block; color:inherit; border:1px solid var(--border); border-radius:4px; padding:14px 16px; }
.community-card h2 { margin:6px 0; overflow-wrap:anywhere; }
.community-card-link { display:block; color:inherit; }
.retained-list { margin:8px 0 0; padding-inline-start:20px; }
.community-summary { color:var(--muted); margin:0 0 8px; overflow-wrap:anywhere; }
.unsourced-note { border-left:3px solid #c79a45; background:#fdf7e8; color:#5a4a2a; padding:5px 9px; font-size:13px; margin:6px 0; }
.unsourced-badge { color:#8a5a15; font-weight:700; }
</style>
