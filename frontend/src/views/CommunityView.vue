<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { communityApi } from '../api/community'
import type { CommunityCase, CommunityOutcomeGroup, RankView } from '../api/community'
import { categories, categoryText } from '../api/cases'
import { formatShanghai } from '../utils/time'
import CommunityNotices from '../components/CommunityNotices.vue'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const maxPinned = 15
const defaultTypes = categories.map(type => type.value)
const pinnedKey = `community-pinned-types:${auth.account?.id ?? 'guest'}`
const pinnedTypes = ref(readPinnedTypes())
const draftTypes = ref<string[]>([]), foundTypes = ref<string[]>([])
const typeDialog = ref<HTMLDialogElement | null>(null)
const typeMode = ref<'other' | 'custom'>('other'), typeSearch = ref(''), typeMessage = ref('')
const catalogStatus = ref<'idle' | 'loading' | 'ready' | 'error'>('idle')
const items = ref<CommunityCase[]>([]), cursor = ref<string | null>(null), hasMore = ref(false)
const busy = ref(true), error = ref('')
const ranking = ref<RankView[]>([]), rankingAsOf = ref('')
const rankingBusy = ref(true), rankingError = ref('')
const groups = ref<CommunityOutcomeGroup[]>([])
const queryText = ref(''), submittedSearch = ref(''), categoryFilter = ref(''), feedFilter = ref('ALL')
const filters = [['ALL', '全部'], ['HOT', '热门'], ['LATEST', '最新']] as const
const personalFilters = [['NEEDS_WORK', '待完善'], ['TO_VOTE', '待我投票'], ['PARTICIPATED', '我参与的']] as const
const selectedTopicId = ref('')
const groupsBusy = ref(true), groupsError = ref('')
let feedRequest = 0, rankingRequest = 0
const visibleGroups = computed(() => selectedTopicId.value
  ? groups.value.filter(group => group.topicId === selectedTopicId.value)
  : groups.value.filter(group => group.outcomes.length > 0 && !items.value.some(item => item.topicId === group.topicId)))
const outcomesByTopic = computed(() => new Map(groups.value.map(group => [group.topicId, group.outcomes])))
const otherCategory = computed(() => categoryFilter.value && !pinnedTypes.value.includes(categoryFilter.value) ? categoryFilter.value : '')
const typeOptions = computed(() => {
  const query = typeSearch.value.trim().toLocaleLowerCase()
  return [...new Set([...defaultTypes, ...foundTypes.value, ...pinnedTypes.value])]
    .filter(type => (typeMode.value === 'custom' || !pinnedTypes.value.includes(type))
      && categoryText(type).toLocaleLowerCase().includes(query))
})

function readPinnedTypes() {
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(pinnedKey) ?? 'null')
    if (Array.isArray(saved)) {
      return [...new Set(saved.filter((value): value is string => typeof value === 'string' && Boolean(value.trim())))].slice(0, maxPinned)
    }
  } catch { /* Ignore unavailable or invalid preferences. */ }
  return [...defaultTypes]
}

async function loadTypes() {
  if (catalogStatus.value === 'loading' || catalogStatus.value === 'ready') return
  catalogStatus.value = 'loading'
  try {
    const discovered = new Set(foundTypes.value)
    let nextCursor: string | undefined
    do {
      const page = await communityApi.list(undefined, nextCursor, undefined, 'ALL', 100)
      for (const { category } of page.items) discovered.add(category)
      nextCursor = page.nextCursor ?? undefined
    } while (nextCursor)
    foundTypes.value = [...discovered]
    catalogStatus.value = 'ready'
  } catch { catalogStatus.value = 'error' }
}

function openTypes(mode: 'other' | 'custom') {
  typeMode.value = mode
  typeSearch.value = ''
  typeMessage.value = ''
  draftTypes.value = [...pinnedTypes.value]
  typeDialog.value?.showModal()
  void loadTypes()
}

function togglePinned(type: string) {
  typeMessage.value = ''
  if (draftTypes.value.includes(type)) draftTypes.value = draftTypes.value.filter(value => value !== type)
  else if (draftTypes.value.length < maxPinned) draftTypes.value = [...draftTypes.value, type]
  else typeMessage.value = `已选满 ${maxPinned} 个类型，请先取消一项。`
}

function typeLabel(type: string) {
  const label = categoryText(type)
  return label === type ? label : `${label}（历史类型）`
}

function saveTypes() {
  pinnedTypes.value = [...draftTypes.value]
  try { localStorage.setItem(pinnedKey, JSON.stringify(pinnedTypes.value)) } catch { /* Keep the current page selection. */ }
  typeDialog.value?.close()
}

function selectCategory(type: string) {
  selectedTopicId.value = ''
  if (categoryFilter.value === type) return
  categoryFilter.value = type
  if (feedFilter.value !== 'HOT') void load()
  void loadRanking()
}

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
  if (filter === 'HOT') {
    if (!rankingBusy.value) void loadRanking()
  } else if (changed) void load()
}

// 热榜与主列表分别加载：热榜失败只显示行内提示，不影响列表与分页。
async function loadRanking() {
  const request = ++rankingRequest
  rankingBusy.value = true; rankingError.value = ''
  try {
    const page = await communityApi.ranking({ category: categoryFilter.value || undefined })
    if (request !== rankingRequest) return
    ranking.value = page.items
    rankingAsOf.value = page.asOf
  } catch (cause) {
    if (request !== rankingRequest) return
    ranking.value = []; rankingAsOf.value = ''
    rankingError.value = cause instanceof Error ? cause.message : '加权热榜加载失败，请重试'
  } finally { if (request === rankingRequest) rankingBusy.value = false }
}

onMounted(() => { void load(); void loadRanking(); void loadGroups() })
</script>

<template>
  <div class="home-layout case-page" data-testid="community" :aria-busy="busy">
    <header class="community-heading">
      <div>
        <h1>志愿者社区</h1>
        <p>从一条反诈案例开始，补充线索、参与评议，查看采纳结果。</p>
      </div>
      <RouterLink to="/cases/new" class="button button-primary">提交案例</RouterLink>
    </header>

    <div class="community-layout">
      <div class="community-main">
        <section class="configuration-section case-filters" aria-labelledby="case-list-title">
          <h2 id="case-list-title">社区案例</h2>
          <form class="category-filter feed-search" @submit.prevent="selectedTopicId = ''; submittedSearch = queryText.trim(); if (feedFilter === 'HOT') feedFilter = 'ALL'; load()">
            <label>标题或关键词 <input v-model="queryText" maxlength="120" /></label>
            <button class="button button-light">搜索</button>
          </form>
          <div class="category-filter" role="group" aria-label="按原案例筛选">
            <button v-for="[value, label] in filters" :key="value" class="chip" :class="{ 'chip-active': !selectedTopicId && feedFilter === value }"
              type="button" :aria-pressed="!selectedTopicId && feedFilter === value" :data-testid="value === 'ALL' ? 'community-category-all' : undefined"
              @click="selectFeed(value)">{{ label }}</button>
          </div>
          <div class="case-type-row" role="group" aria-label="诈骗类型筛选">
            <div class="type-scroll" data-testid="community-type-scroll">
              <button class="chip" type="button" :class="{ 'chip-active': !categoryFilter }" :aria-pressed="!categoryFilter"
                @click="selectCategory('')">全部类型</button>
              <button v-for="type in pinnedTypes" :key="type" class="chip" type="button"
                :class="{ 'chip-active': categoryFilter === type }" :aria-pressed="categoryFilter === type"
                @click="selectCategory(type)">{{ typeLabel(type) }}</button>
            </div>
            <div class="type-actions">
              <button class="chip" type="button" :class="{ 'chip-active': otherCategory }" aria-haspopup="dialog"
                @click="openTypes('other')">其他<span v-if="otherCategory"> · {{ typeLabel(otherCategory) }}</span></button>
              <button class="chip type-custom" type="button" aria-haspopup="dialog" @click="openTypes('custom')">自定义</button>
            </div>
          </div>
          <details v-if="groups.length" class="outcome-filters" :open="Boolean(selectedTopicId)">
            <summary>按案例查看保留结果</summary>
            <div class="category-filter">
              <button v-for="group in groups" :key="group.topicId" class="chip"
                :class="{ 'chip-active': selectedTopicId === group.topicId }" type="button"
                :aria-pressed="selectedTopicId === group.topicId" data-testid="community-case-filter"
                @click="selectedTopicId = group.topicId">{{ group.title }}</button>
            </div>
          </details>
        </section>
        <section v-if="!selectedTopicId && feedFilter !== 'HOT'" aria-label="案例列表">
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
                  <div class="case-meta">
                    <span>{{ categoryText(item.category) }} · ★{{ item.stars ?? '—' }}</span>
                    <span v-if="item.published" class="published-label">已有采纳版本</span>
                  </div>
                  <h2>{{ item.stats?.title ?? categoryText(item.category) }}</h2>
                  <p v-if="item.published" class="field-help">已更新为评议 #{{ item.published.reviewId }} 通过的版本</p>
                  <p class="community-summary">{{ (item.published?.text ?? item.text).slice(0, 80) }}{{ (item.published?.text ?? item.text).length > 80 ? '…' : '' }}</p>
                  <p v-if="item.unsourced" class="unsourced-note" data-testid="community-unsourced"><strong class="unsourced-badge">无来源</strong> 未核实事实，仅社区讨论</p>
                  <p v-if="item.stats" class="field-help">{{ item.stats.participantCount }} 人参与 · {{ item.stats.commentCount }} 条评论 ·
                    {{ item.stats.proposalCount }} 项提议 · {{ item.stats.branchCount }} 个分支 · {{ item.stats.adaptationCount }} 个版本可交接演绎 ·
                    {{ formatShanghai(item.stats.updatedAt) }} 更新</p>
                  <p v-else class="field-help">固定版本 {{ item.versionId }} · 已脱敏来源 {{ item.sources.length }} 条</p>
                  <span class="case-entry">查看案例</span>
                </RouterLink>
                <div v-if="outcomesByTopic.get(item.topicId)?.length" class="retained-results">
                  <p class="field-help">评议结果</p>
                  <ul class="retained-list">
                    <li v-for="outcome in outcomesByTopic.get(item.topicId)" :key="outcome.reviewId">
                      <RouterLink :to="{ path: `/community/cases/${item.topicId}`, query: { review: outcome.reviewId } }">{{ outcome.title }}</RouterLink>
                    </li>
                  </ul>
                </div>
              </article>
            </li>
          </ul>
          <button v-if="hasMore && !error" class="button button-light" data-testid="community-more" :disabled="busy" :aria-busy="busy" @click="load(true)">{{ busy ? '正在读取…' : '加载更多' }}</button>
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
              data-testid="community-outcome">
              <RouterLink :to="{ path: `/community/cases/${group.topicId}`, query: { review: outcome.reviewId } }">{{ outcome.title }}</RouterLink>
            </li>
          </ul>
          <p v-else class="field-help" data-testid="community-outcomes-empty">这个案例目前没有保留结果。</p>
        </section>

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
          <div v-if="!rankingBusy && !rankingError && !ranking.length" class="field-help" data-testid="community-ranking-empty">
            <p>{{ categoryFilter ? '这个类型暂无已采纳案例上榜。' : '暂无已采纳案例上榜。案例通过首次评议后才有资格上榜。' }}</p>
            <button v-if="categoryFilter" type="button" class="text-button" @click="selectCategory('')">查看全部类型的热榜</button>
            <button v-else-if="feedFilter === 'HOT'" type="button" class="text-button" @click="selectFeed('ALL')">返回案例列表</button>
          </div>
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
      </div>
      <aside class="community-aside" aria-label="个人社区记录">
        <nav class="configuration-section personal-community" aria-labelledby="personal-community-title">
          <h2 id="personal-community-title">我的社区</h2>
          <div class="personal-filters" role="group" aria-label="我的案例筛选">
            <button v-for="[value, label] in personalFilters" :key="value" type="button" class="text-button"
              :aria-pressed="!selectedTopicId && feedFilter === value" @click="selectFeed(value)">{{ label }}</button>
          </div>
          <RouterLink to="/cases">我的投稿</RouterLink>
          <RouterLink to="/me?kind=CONTRIBUTION">我的提议</RouterLink>
          <RouterLink to="/me?kind=REVIEW">我的贡献</RouterLink>
        </nav>
        <CommunityNotices />
      </aside>
    </div>
    <dialog ref="typeDialog" class="type-dialog" aria-labelledby="type-dialog-title">
      <header class="section-heading">
        <h2 id="type-dialog-title">{{ typeMode === 'custom' ? '自定义诈骗类型' : '其他诈骗类型' }}</h2>
        <button class="text-button" type="button" aria-label="关闭类型选择" @click="typeDialog?.close()">关闭</button>
      </header>
      <label class="type-search">查找诈骗类型<input v-model="typeSearch" type="search" placeholder="输入类型名称" autofocus /></label>
      <p v-if="typeMode === 'custom'" class="field-help" aria-live="polite">已选 {{ draftTypes.length }} / {{ maxPinned }} 个快捷类型</p>
      <p v-if="catalogStatus === 'loading'" class="field-help" role="status">正在读取社区案例类型…</p>
      <p v-if="catalogStatus === 'error'" class="field-help" role="alert">部分案例类型暂未加载。<button class="text-button" type="button" @click="loadTypes">重试</button></p>
      <div class="type-options" role="group" aria-label="可选诈骗类型">
        <template v-if="typeMode === 'custom'">
          <label v-for="type in typeOptions" :key="type" class="type-option">
            <input type="checkbox" :checked="draftTypes.includes(type)"
              @change="togglePinned(type); ($event.target as HTMLInputElement).checked = draftTypes.includes(type)" />
            {{ typeLabel(type) }}
          </label>
        </template>
        <button v-for="type in typeMode === 'other' ? typeOptions : []" :key="type" type="button" class="type-option"
          @click="selectCategory(type); typeDialog?.close()">{{ typeLabel(type) }}</button>
      </div>
      <p v-if="!typeOptions.length && catalogStatus === 'ready'" class="field-help">{{ typeSearch ? '没有匹配的诈骗类型。' : '当前没有其他可选类型。' }}</p>
      <p v-if="typeMessage" class="field-help" role="status">{{ typeMessage }}</p>
      <footer v-if="typeMode === 'custom'" class="type-dialog-actions">
        <button class="button button-light" type="button" @click="typeDialog?.close()">取消</button>
        <button class="button button-primary" type="button" @click="saveTypes">保存</button>
      </footer>
    </dialog>
  </div>
</template>

<style scoped>
.community-layout { display:grid; grid-template-columns:minmax(0,1fr) minmax(14rem,18rem); gap:24px; align-items:start; }
.community-main,.community-aside { min-width:0; }
.community-heading { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:16px; margin-bottom:20px; padding:24px 26px; border-left:4px solid var(--accent); background:var(--navy); color:#f8fafc; }
.community-heading h1 { margin:0 0 8px; }
.community-heading p { margin:0; color:var(--ice); }
.community-heading .button-primary { background:var(--accent); color:var(--night); }
.case-filters { border-top:3px solid var(--navy); }
.case-filters h2,.personal-community h2 { margin:0 0 12px; font-size:20px; }
.personal-community { display:grid; gap:6px; }
.personal-community :is(a,button) { text-align:left; color:#254e70; padding:7px 8px; font-size:14px; }
.personal-community :is(a,button):hover,.personal-community button[aria-pressed='true'] { background:var(--ice); }
.outcome-filters { margin-top:14px; padding-top:10px; border-top:1px solid var(--border); }
.outcome-filters summary { color:#254e70; font-size:14px; cursor:pointer; }
.outcome-filters .category-filter { margin-top:8px; }
.community-main > section + .ranking-section { margin-top:16px; }
.category-filter { display:flex; flex-wrap:wrap; gap:8px; }
.feed-search { display:grid; grid-template-columns:minmax(0,1fr) auto; margin:12px 0 16px; align-items:end; }
.feed-search label { display:grid; gap:4px; font-size:13px; color:var(--muted); }
.feed-search input,.type-search input { width:100%; min-width:0; padding:8px; border:1px solid var(--border); border-radius:4px; color:var(--ink); background:#fff; }
.chip { border:1px solid var(--border); background:var(--surface); border-radius:999px; padding:6px 12px; cursor:pointer; }
.chip-active { background:var(--navy); color:#fff; border-color:var(--navy); }
.personal-filters { display:grid; gap:6px; }
.case-type-row { display:flex; align-items:flex-start; gap:10px; margin-top:12px; padding-top:12px; border-top:1px solid var(--border); }
.type-scroll { display:flex; gap:8px; min-width:0; overflow-x:auto; overscroll-behavior-x:contain; padding:4px 3px 6px; }
.type-scroll .chip { flex:none; white-space:nowrap; }
.type-actions { display:flex; gap:6px; flex:none; padding-top:4px; margin-left:auto; }
.type-actions button { white-space:nowrap; max-width:10rem; overflow:hidden; text-overflow:ellipsis; }
.type-custom { color:#254e70; font-weight:700; }
.type-dialog { width:min(620px,calc(100% - 28px)); max-height:calc(100dvh - 32px); padding:20px; color:var(--ink); background:var(--surface); border:1px solid var(--border); border-radius:6px; }
.type-dialog::backdrop { background:rgb(12 23 39 / .5); }
.type-search { display:grid; gap:5px; margin:12px 0; font-size:14px; }
.type-options { display:grid; grid-template-columns:repeat(auto-fit,minmax(190px,1fr)); gap:6px; max-height:36vh; overflow:auto; padding:5px; }
.type-option { display:flex; gap:8px; align-items:center; padding:8px; text-align:left; font:inherit; color:var(--ink); border:1px solid var(--border); background:#fff; border-radius:4px; }
.type-option:hover,.type-option:has(input:checked) { background:var(--ice); }
.type-dialog-actions { display:flex; justify-content:flex-end; gap:8px; margin-top:12px; }
.ranking-section { border-top:3px solid #486e8b; }
.ranking-note { margin:6px 0 12px; }
.ranking-load-error { border-left:4px solid #c79a45; background:#fdf7e8; color:#5a4a2a; padding:8px 12px; font-size:13px; margin:8px 0; }
.ranking-load-error .text-button { color:#254e70; }
.ranking-table { border:1px solid var(--border); border-radius:4px; overflow-x:auto; background:var(--surface); }
.ranking-row { display:grid; grid-template-columns:0.5fr 1.7fr 0.9fr 0.8fr 0.9fr 1fr 0.8fr; gap:8px; padding:9px 12px; border-top:1px solid var(--border); align-items:center; min-width:650px; }
.ranking-head { background:#e2edf4; color:var(--muted); font-size:13px; font-weight:700; border-top:0; }
.score-help { cursor:help; text-decoration:underline dotted; text-underline-offset:3px; }
.ranking-item { color:inherit; }
.ranking-item:hover,.ranking-item:focus-visible { background:#eaf4fb; outline-offset:-3px; }
.ranking-score { font-weight:700; font-variant-numeric:tabular-nums; }
.community-list { list-style:none; margin:0 0 16px; padding:0; display:grid; gap:10px; }
.community-card { display:block; color:inherit; border:1px solid var(--border); border-radius:4px; padding:16px 18px; margin:0; }
.community-card h2 { margin:7px 0; font-size:clamp(19px,2vw,23px); overflow-wrap:anywhere; }
.community-card-link { display:block; color:inherit; }
.retained-results { margin-top:12px; padding-top:8px; border-top:1px solid var(--border); }
.retained-list { margin:4px 0 0; padding-inline-start:18px; }
.case-meta { display:flex; flex-wrap:wrap; justify-content:space-between; gap:4px 12px; color:var(--muted); font-size:13px; }
.published-label { color:#205c4e; font-weight:700; }
.case-entry { display:inline-block; margin-top:8px; color:#254e70; font-size:14px; font-weight:700; }
.community-card-link:hover .case-entry { text-decoration:underline; }
.community-summary { color:var(--muted); margin:0 0 8px; overflow-wrap:anywhere; }
.unsourced-note { border-left:3px solid #c79a45; background:#fdf7e8; color:#5a4a2a; padding:5px 9px; font-size:13px; margin:6px 0; }
.unsourced-badge { color:#8a5a15; font-weight:700; }
@media (max-width:900px) {
  .community-layout { display:flex; flex-direction:column; gap:12px; }
  .community-aside { order:-1; width:100%; }
  .community-main { width:100%; }
  .personal-community { grid-template-columns:repeat(auto-fit,minmax(120px,1fr)); margin-bottom:0; }
  .personal-community h2 { grid-column:1 / -1; margin-bottom:0; }
  .personal-filters { display:flex; flex-wrap:wrap; gap:4px; grid-column:1 / -1; }
}
@media (max-width:560px) {
  .community-heading { padding:18px; }
  .type-actions button:first-child { max-width:5.5rem; }
}
</style>
