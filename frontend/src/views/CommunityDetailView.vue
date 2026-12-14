<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import {
  communityApi, applicableModeText, contributionStatusText, reviewKindText, reviewStatusText,
  type CommentView, type CommunityDetail, type JobStatus, type RankView, type ReviewView, type Vote,
} from '../api/community'
import { useAuthStore } from '../stores/auth'
import { categoryText } from '../api/cases'
import { formatShanghai } from '../utils/time'
import { condenseSegments, wordDiff, type DiffSegment } from '../utils/wordDiff'

type Tab = 'home' | 'discussion' | 'contribute' | 'reviews'

const route = useRoute()
const topicId = String(route.params.id)
const detail = ref<CommunityDetail | null>(null)
const reviews = ref<ReviewView[]>([])
const comments = ref<CommentView[]>([])
const rankRow = ref<RankView | null>(null)
const loading = ref(true), error = ref(''), tab = ref<Tab>('home'), caseInfoExpanded = ref(true)
const likeBusy = ref(false)

const commentCursor = ref<string | null>(null), commentsHasMore = ref(false), commentsLoading = ref(false)
const commentText = ref(''), commentBusy = ref(false), commentError = ref('')

const contributionText = ref(''), contributionRefs = ref<string[]>([]), sourceCommentId = ref<string | null>(null)
const contributionBusy = ref(false), contributionError = ref(''), contributionStatus = ref<JobStatus | null>(null)
const contributionId = ref<string | null>(null)

const voteBusy = ref<string | null>(null), voteError = ref('')
const expandedDiffs = ref<Record<string, boolean>>({})
const chatStream = ref<HTMLElement | null>(null)

const auth = useAuthStore()
const myId = computed(() => auth.account?.id ?? '')
const category = computed(() => (detail.value ? categoryText(detail.value.category) : ''))
const newsLinks = computed(() => (detail.value?.sources ?? []).filter(source => Boolean(source.url)))
const otherEvidence = computed(() => detail.value?.sources ?? [])
const heat = computed(() => rankRow.value?.score ?? '—')
const rank = computed(() => (rankRow.value ? `#${rankRow.value.rank}` : '暂未上榜'))
const chatMessages = computed(() => [...comments.value].reverse())
const tabItems: Array<{ key: Tab; label: string; testid: string }> = [
  { key: 'home', label: '案例主页', testid: 'community-tab-home' },
  { key: 'discussion', label: '讨论', testid: 'community-tab-discussion' },
  { key: 'contribute', label: '补充与纠错', testid: 'community-tab-contribute' },
  { key: 'reviews', label: '固定版本评议', testid: 'community-tab-reviews' },
]

async function load() {
  loading.value = true; error.value = ''
  // A first visit always lands on the case home with the case information expanded.
  tab.value = 'home'
  caseInfoExpanded.value = true
  try {
    const [caseDetail, commentPage, reviewPage, ranking] = await Promise.all([
      communityApi.get(topicId),
      communityApi.comments(topicId),
      communityApi.reviews(topicId),
      communityApi.ranking({ limit: 100 }),
    ])
    detail.value = caseDetail
    comments.value = commentPage.items
    commentCursor.value = commentPage.nextCursor ?? null
    commentsHasMore.value = Boolean(commentPage.nextCursor)
    reviews.value = reviewPage.items
    rankRow.value = ranking.items.find(row => row.topicId === topicId) ?? null
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '社区详情加载失败，请重试'
  } finally { loading.value = false }
}

function selectTab(next: Tab) {
  tab.value = next
  if (next !== 'home') caseInfoExpanded.value = false
  if (next === 'discussion') {
    window.requestAnimationFrame(() => document.getElementById('discussion-section')?.scrollIntoView({ block: 'start' }))
    void scrollChatToBottom()
  }
}

async function scrollChatToBottom() {
  await nextTick()
  const element = chatStream.value
  if (element) element.scrollTop = element.scrollHeight
}

function collapseOnScroll() {
  if (tab.value !== 'discussion' || !caseInfoExpanded.value) return
  if (window.scrollY > 320) caseInfoExpanded.value = false
}

async function toggleLike() {
  if (!detail.value || likeBusy.value) return
  likeBusy.value = true
  try {
    const result = await communityApi.setLike(topicId, !detail.value.liked)
    detail.value = { ...detail.value, liked: result.active, likeCount: result.count }
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '点赞操作失败，请重试'
  } finally { likeBusy.value = false }
}

async function sendComment() {
  const text = commentText.value.trim()
  if (!text || commentBusy.value) return
  commentBusy.value = true; commentError.value = ''
  try {
    const created = await communityApi.addComment(topicId, text)
    comments.value = [created, ...comments.value]
    if (detail.value) detail.value = { ...detail.value, commentCount: detail.value.commentCount + 1 }
    commentText.value = ''
    void scrollChatToBottom()
  } catch (cause) {
    commentError.value = cause instanceof Error ? cause.message : '评论发送失败，请重试'
  } finally { commentBusy.value = false }
}

async function loadMoreComments() {
  if (!commentCursor.value || commentsLoading.value) return
  commentsLoading.value = true
  try {
    const page = await communityApi.comments(topicId, commentCursor.value)
    comments.value = [...comments.value, ...page.items]
    commentCursor.value = page.nextCursor ?? null
    commentsHasMore.value = Boolean(page.nextCursor)
  } catch (cause) {
    commentError.value = cause instanceof Error ? cause.message : '更多讨论加载失败，请重试'
  } finally { commentsLoading.value = false }
}

function forwardComment(comment: CommentView) {
  sourceCommentId.value = comment.commentId
  contributionText.value = comment.text
  contributionError.value = ''
  tab.value = 'contribute'
}

function toggleContributionRef(id: string) {
  contributionRefs.value = contributionRefs.value.includes(id)
    ? contributionRefs.value.filter(value => value !== id)
    : [...contributionRefs.value, id]
}

async function submitContribution() {
  const text = contributionText.value.trim()
  if (!detail.value || !text || contributionBusy.value) return
  contributionBusy.value = true; contributionError.value = ''
  try {
    const created = await communityApi.contribute(topicId, {
      baseVersionId: detail.value.versionId,
      text,
      sourceRefs: contributionRefs.value,
      ...(sourceCommentId.value ? { sourceCommentId: sourceCommentId.value } : {}),
      requestKey: crypto.randomUUID(),
    })
    contributionStatus.value = created.status
    contributionId.value = created.contributionId
    contributionText.value = ''
    contributionRefs.value = []
    sourceCommentId.value = null
  } catch (cause) {
    contributionError.value = cause instanceof Error ? cause.message : '建议提交失败，请重试'
  } finally { contributionBusy.value = false }
}

async function castVote(review: ReviewView, position: Vote) {
  if (voteBusy.value || review.status !== 'OPEN') return
  voteBusy.value = review.reviewId; voteError.value = ''
  try {
    const updated = review.myVote === position
      ? await communityApi.withdrawVote(review.reviewId, review.frozenHash)
      : await communityApi.vote(review.reviewId, { frozenHash: review.frozenHash, position })
    reviews.value = reviews.value.map(item => (item.reviewId === updated.reviewId ? updated : item))
  } catch (cause) {
    voteError.value = cause instanceof Error ? cause.message : '投票操作失败，请重试'
  } finally { voteBusy.value = null }
}

function diffSegments(review: ReviewView, index: number): { collapsed: DiffSegment[]; full: DiffSegment[]; expandable: boolean } {
  const item = review.diff[index]
  const full = wordDiff(item.before, item.after)
  const changed = full.some(segment => segment.type !== 'same')
  const expandable = changed && full.reduce((total, segment) => total + segment.text.length, 0) > 160
  return { collapsed: expandable ? condenseSegments(full) : full, full, expandable }
}

function diffKey(review: ReviewView, index: number) { return `${review.reviewId}-${index}` }
function toggleDiff(key: string) { expandedDiffs.value = { ...expandedDiffs.value, [key]: !expandedDiffs.value[key] } }

function scopeText(scope: string) {
  if (scope === 'CASE') return '案例范围'
  if (scope === 'PUBLIC') return '公开范围'
  if (scope === 'TEACHING') return '教学演练范围'
  return scope
}

function evidenceTypeText(type: string) {
  return { DOCUMENT: '文档', LINK: '新闻链接', TESTIMONY: '当事人陈述', TEACHING: '教学材料' }[type] ?? type
}

onMounted(() => { void load(); window.addEventListener('scroll', collapseOnScroll, { passive: true }) })
onBeforeUnmount(() => window.removeEventListener('scroll', collapseOnScroll))
</script>

<template>
  <div class="home-layout case-page" data-testid="community-detail">
    <p v-if="loading" class="loading-state motion-pending" data-testid="community-detail-loading" role="status">正在读取案例…</p>
    <section v-else-if="error && !detail" class="load-error" data-testid="community-detail-error" role="alert">
      <p>{{ error }}</p>
      <button class="button button-primary" data-testid="community-detail-retry" @click="load">重新读取</button>
    </section>

    <template v-else-if="detail">
      <header class="configuration-section case-hero">
        <p class="eyebrow">{{ category }} · 固定版本 {{ detail.versionId }} · ★{{ detail.stars ?? '—' }}</p>
        <h1 data-testid="community-case-title">{{ category }}</h1>
        <p v-if="detail.unsourced" class="unsourced-note" data-testid="community-unsourced">
          <strong class="unsourced-badge">无来源</strong> 未核实事实，仅社区讨论
        </p>
        <p class="field-help">这里展示已通过检查并完成脱敏的固定版本；评议内容不会自动改变公共画像，也不发布素材。</p>
        <div class="hero-stats">
          <button class="like-button" :class="{ liked: detail.liked }" :aria-pressed="detail.liked" :disabled="likeBusy"
            data-testid="community-like" @click="toggleLike">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M7 22V10l5-8 1.4 1.4a2 2 0 0 1 .6 1.7L13 10h6a2 2 0 0 1 2 2.3l-1.2 7A2 2 0 0 1 17.8 22H7Zm0 0H3V10h4" /></svg>
            <span data-testid="community-like-count">{{ detail.likeCount }}</span>
          </button>
          <span class="stat" data-testid="community-comment-count">评论 <strong>{{ detail.commentCount }}</strong></span>
          <span class="stat" data-testid="community-heat">热度 <strong>{{ heat }}</strong></span>
          <span class="stat" data-testid="community-rank">排名 <strong>{{ rank }}</strong></span>
          <button class="button button-light" data-testid="community-join-discussion" @click="selectTab('discussion')">参与讨论</button>
          <button class="button button-light" data-testid="community-go-contribute" @click="selectTab('contribute')">补充与纠错</button>
        </div>
      </header>

      <nav class="community-tabs" role="tablist" aria-label="案例分区">
        <button v-for="item in tabItems" :key="item.key" class="tab-button" :class="{ active: tab === item.key }"
          role="tab" :aria-selected="tab === item.key" :data-testid="item.testid" @click="selectTab(item.key)">{{ item.label }}</button>
      </nav>

      <section v-show="tab === 'home'" class="tab-panel" data-testid="community-panel-home">
        <section class="configuration-section" data-testid="community-case-info">
          <div class="section-heading">
            <h2>案例信息</h2>
            <button class="text-button" data-testid="community-case-info-toggle" @click="caseInfoExpanded = !caseInfoExpanded">
              {{ caseInfoExpanded ? '收起' : '展开' }}
            </button>
          </div>
          <div v-show="caseInfoExpanded" class="case-info-body">
            <p><strong>诈骗场景：</strong>{{ category }}</p>
            <p><strong>完整度：</strong>★{{ detail.stars ?? '—' }}（{{ detail.reviewVerdict }}）</p>
            <p><strong>固定版本：</strong>{{ detail.versionId }} · 已脱敏来源 {{ detail.sources.length }} 条</p>
            <p v-if="detail.missing.length"><strong>材料缺口：</strong>{{ detail.missing.join('；') }}</p>
            <p class="case-body" data-testid="community-case-text">{{ detail.text }}</p>
          </div>
        </section>

        <section v-if="newsLinks.length" class="configuration-section" data-testid="community-news">
          <h2>新闻链接</h2>
          <p class="field-help">仅展示服务端确认可公开的新闻原文链接；其它链接不会自动放开。</p>
          <ul class="news-list">
            <li v-for="link in newsLinks" :key="link.id">
              <a :href="link.url!" target="_blank" rel="noopener noreferrer" data-testid="community-news-link">{{ link.quote || link.url }}</a>
            </li>
          </ul>
        </section>

        <section class="configuration-section" data-testid="community-other-evidence">
          <h2>其他证据</h2>
          <p class="field-help">社区只接收处理过的摘录：聊天截图保留能说明案情的对话，并遮盖姓名、头像、账号等可识别信息；接口不提供原图或原文件。</p>
          <ul v-if="otherEvidence.length" class="evidence-list">
            <li v-for="source in otherEvidence" :key="source.id" data-testid="community-evidence-item">
              <span class="evidence-type">{{ evidenceTypeText(source.type) }}</span>
              <p>{{ source.quote }}</p>
            </li>
          </ul>
          <p v-else class="field-help" data-testid="community-evidence-gap">
            本条案例暂无来源，未核实事实，仅社区讨论；如补充了可核实的材料，会再进入检查与评议。
          </p>
        </section>
      </section>

      <section v-show="tab === 'discussion'" id="discussion-section" class="tab-panel" data-testid="community-panel-discussion">
        <section class="configuration-section chat-shell">
          <div class="section-heading"><h2>讨论</h2><span class="quiet-label">群聊风格 · 最新在最下方</span></div>
          <p class="field-help">普通评论只用于讨论，不会自动送给 AI；评论作者可以主动把它转成补充建议。</p>
          <button v-if="commentsHasMore" class="button button-light chat-more" :disabled="commentsLoading" data-testid="community-comments-more" @click="loadMoreComments">
            {{ commentsLoading ? '正在加载…' : '加载更早讨论' }}
          </button>
          <div ref="chatStream" class="chat-stream" data-testid="community-chat-stream">
            <p v-if="!comments.length" class="chat-empty" data-testid="community-comments-empty">还没有评论，来发第一条讨论。</p>
            <div v-for="comment in chatMessages" :key="comment.commentId" class="chat-row" :class="{ mine: comment.authorId === myId }" data-testid="community-comment">
              <span class="chat-avatar" aria-hidden="true">{{ comment.authorId === myId ? '我' : '志' }}</span>
              <div class="chat-main">
                <div class="chat-meta">
                  <span>{{ comment.authorId === myId ? '我' : `志愿者 ${comment.authorId}` }}</span>
                  <time>{{ formatShanghai(comment.createdAt) }}</time>
                </div>
                <div class="chat-bubble">
                  <p>{{ comment.text }}</p>
                  <button v-if="comment.authorId === myId" class="text-button" data-testid="community-forward" @click="forwardComment(comment)">
                    转为补充或纠错
                  </button>
                </div>
              </div>
            </div>
          </div>
          <div class="chat-composer">
            <div class="chat-compose-row">
              <textarea v-model="commentText" rows="3" maxlength="16000" placeholder="写下你的讨论或线索（请勿填写电话号码、住址等个人信息）"
                data-testid="community-comment-input" @keydown.enter.exact.prevent="sendComment" />
              <button class="button button-primary" :disabled="commentBusy || !commentText.trim()" data-testid="community-comment-submit" @click="sendComment">
                {{ commentBusy ? '正在发送…' : '发送' }}
              </button>
            </div>
            <p class="field-help chat-compose-hint">Enter 发送，Shift+Enter 换行；讨论不会自动送给 AI。</p>
            <p v-if="commentError" class="inline-error" data-testid="community-comment-error" role="alert">{{ commentError }}</p>
          </div>
        </section>
      </section>

      <section v-show="tab === 'contribute'" class="tab-panel" data-testid="community-panel-contribute">
        <section class="configuration-section">
          <h2>补充与纠错</h2>
          <p class="field-help" data-testid="community-contribution-hint">
            案例少了什么，或哪里写错了？请指出对应内容并说明依据。提交建议不会直接修改原案例。
          </p>
          <p v-if="sourceCommentId" class="quiet-label" data-testid="community-forward-note">由本人评论 #{{ sourceCommentId }} 转来，可在下方继续说明。</p>
          <label class="field-label">建议内容</label>
          <textarea v-model="contributionText" rows="5" maxlength="16000" placeholder="说明补充或更正的事实、依据和适用范围"
            data-testid="community-contribution-input" />
          <fieldset v-if="detail.sources.length" class="refs-fieldset">
            <legend>引用本案例的脱敏来源（可选）</legend>
            <label v-for="source in detail.sources" :key="source.id" class="ref-option">
              <input type="checkbox" :checked="contributionRefs.includes(source.id)" :value="source.id"
                :data-testid="`community-contribution-ref-${source.id}`" @change="toggleContributionRef(source.id)" />
              <span>{{ source.quote }}</span>
            </label>
          </fieldset>
          <button class="button button-primary" :disabled="contributionBusy || !contributionText.trim()" data-testid="community-contribution-submit" @click="submitContribution">
            {{ contributionBusy ? '正在提交…' : '建议补充或纠错' }}
          </button>
          <p v-if="contributionError" class="inline-error" data-testid="community-contribution-error" role="alert">{{ contributionError }}</p>
          <p v-if="contributionStatus" class="status-hint" data-testid="community-contribution-status" role="status">
            建议 #{{ contributionId }} 已记录（{{ contributionStatus }}）：{{ contributionStatusText(contributionStatus) }}。
            {{ contributionStatus === 'FAILED' ? 'AI 归并待处理，可稍后刷新或联系管理员重试。' : '归并成功后会以候选版本进入固定版本评议，不会直接修改原案例。' }}
          </p>
        </section>
      </section>

      <section v-show="tab === 'reviews'" class="tab-panel" data-testid="community-panel-reviews">
        <section class="configuration-section">
          <div class="section-heading"><h2>固定版本评议</h2><span class="quiet-label">事实与教学改编分别投票</span></div>
          <p class="field-help">评议开放至少 24 小时，至少 3 位有效投票人、赞成率至少 80% 才通过。开放期内再点一次本人已选立场即可撤票；结束后不可撤票，也不改变既有通过门槛。</p>
          <p v-if="voteError" class="inline-error" data-testid="community-vote-error" role="alert">{{ voteError }}</p>
          <p v-if="!reviews.length" class="field-help" data-testid="community-reviews-empty">当前没有开放的固定版本评议。提交补充建议并归并成功后会进入评议。</p>
          <article v-for="review in reviews" :key="review.reviewId" class="review-card" data-testid="community-review">
            <header class="review-head">
              <div>
                <span class="review-kind">{{ reviewKindText(review.kind) }}</span>
                <span class="review-status" :class="`status-${review.status.toLowerCase()}`">{{ reviewStatusText(review.status) }}</span>
                <span class="quiet-label">{{ scopeText(review.scope) }}</span>
              </div>
              <span v-if="review.kind === 'ADAPTATION'" class="mode-list">
                <span v-for="mode in review.applicableModes" :key="mode" class="mode-tag" data-testid="community-review-mode">{{ applicableModeText(mode) }}</span>
              </span>
            </header>
            <p v-if="review.unsourced" class="unsourced-note" data-testid="community-review-unsourced">
              <strong class="unsourced-badge">无来源</strong> 未核实事实，仅社区讨论
            </p>
            <p><strong>预期效果：</strong>{{ review.effect }}</p>
            <p class="field-help">
              开放于 {{ formatShanghai(review.openedAt) }} · 可结算于 {{ formatShanghai(review.eligibleAt) }} ·
              门槛：{{ review.minVoters }} 人 / {{ review.minPercent }}% · {{ review.forCount }} 赞成 · {{ review.againstCount }} 反对
            </p>
            <details v-if="review.evidence.length" class="review-evidence">
              <summary>脱敏证据摘录（{{ review.evidence.length }} 条）</summary>
              <ul><li v-for="source in review.evidence" :key="source.id">{{ evidenceTypeText(source.type) }}：{{ source.quote }}</li></ul>
            </details>
            <div v-if="review.diff.length" class="diff-block" data-testid="community-review-diff">
              <h3>变更对照</h3>
              <div v-for="(item, index) in review.diff" :key="`${review.reviewId}-${index}`" class="diff-item">
                <p class="diff-field">{{ item.field }}</p>
                <p class="diff-line">
                  <template v-for="(segment, position) in (expandedDiffs[diffKey(review, index)] ? diffSegments(review, index).full : diffSegments(review, index).collapsed)" :key="position">
                    <del v-if="segment.type === 'del'" class="diff-del" data-testid="community-diff-del">{{ segment.text }}</del>
                    <ins v-else-if="segment.type === 'ins'" class="diff-ins" data-testid="community-diff-ins">{{ segment.text }}</ins>
                    <span v-else>{{ segment.text }}</span>
                  </template>
                </p>
                <button v-if="diffSegments(review, index).expandable" class="text-button" data-testid="community-diff-toggle"
                  @click="toggleDiff(diffKey(review, index))">{{ expandedDiffs[diffKey(review, index)] ? '收起为变化点' : '展开全文对照' }}</button>
              </div>
            </div>
            <div class="vote-row">
              <button class="vote-button" :class="{ selected: review.myVote === 'FOR' }" :disabled="review.status !== 'OPEN' || voteBusy === review.reviewId"
                data-testid="community-vote-for" @click="castVote(review, 'FOR')">赞成</button>
              <button class="vote-button" :class="{ selected: review.myVote === 'AGAINST' }" :disabled="review.status !== 'OPEN' || voteBusy === review.reviewId"
                data-testid="community-vote-against" @click="castVote(review, 'AGAINST')">反对</button>
              <span class="field-help" data-testid="community-my-vote">
                {{ review.myVote ? `你已投${review.myVote === 'FOR' ? '赞成' : '反对'}，再点一次可撤票` : '你尚未投票' }}
              </span>
            </div>
          </article>
        </section>
      </section>
    </template>
  </div>
</template>

<style scoped>
.case-hero { border-top: 3px solid var(--navy); background: var(--ice); }
.case-hero h1 { margin: 6px 0 10px; }
.hero-stats { display: flex; flex-wrap: wrap; gap: 14px; align-items: center; margin-top: 12px; }
.stat { color: var(--muted); font-size: 14px; }
.stat strong { color: var(--ink); font-variant-numeric: tabular-nums; }
.like-button { display: inline-flex; align-items: center; gap: 6px; border: 1px solid var(--border); background: var(--surface); border-radius: 999px; padding: 6px 12px; cursor: pointer; font-variant-numeric: tabular-nums; }
.like-button svg { width: 18px; height: 18px; fill: none; stroke: currentColor; stroke-width: 1.8; }
.like-button.liked { border-color: var(--navy); color: var(--navy); }
.like-button.liked svg { fill: currentColor; }
.community-tabs { display: flex; gap: 4px; border-bottom: 1px solid var(--border); margin: 14px 0 0; }
.tab-button { border: 0; background: transparent; padding: 10px 14px; cursor: pointer; color: var(--muted); border-bottom: 3px solid transparent; }
.tab-button.active { color: var(--navy); border-bottom-color: var(--navy); font-weight: 700; }
.tab-panel { margin-top: 14px; }
.case-info-body p { margin: 6px 0; }
.case-body { white-space: pre-wrap; line-height: 1.75; border-left: 3px solid var(--ice-deep, #cfe0ec); padding-left: 12px; }
.news-list, .evidence-list { list-style: none; padding: 0; margin: 8px 0; display: grid; gap: 8px; }
.news-list a { color: var(--navy); text-decoration: underline; overflow-wrap: anywhere; }
.evidence-list li { border: 1px solid var(--border); border-radius: 4px; padding: 8px 10px; }
.evidence-type { display: inline-block; font-size: 12px; color: var(--muted); border: 1px solid var(--border); border-radius: 999px; padding: 1px 8px; margin-bottom: 4px; }
.comment-editor textarea, .tab-panel textarea { width: 100%; box-sizing: border-box; font: inherit; padding: 8px 10px; border: 1px solid var(--border); border-radius: 4px; }
.chat-shell { background: var(--surface); }
.chat-more { margin-bottom: 10px; }
.chat-stream { height: 420px; overflow-y: auto; padding: 12px 14px; border: 1px solid var(--border); border-radius: 6px; background: #f5f7f9; display: flex; flex-direction: column; gap: 12px; }
.chat-empty { color: var(--muted); margin: auto; font-size: 14px; }
.chat-row { display: flex; gap: 8px; align-items: flex-start; max-width: 88%; }
.chat-row.mine { align-self: flex-end; flex-direction: row-reverse; }
.chat-avatar { flex: none; width: 30px; height: 30px; border-radius: 4px; background: var(--ice-deep, #cfe0ec); color: var(--navy); font-size: 13px; display: inline-flex; align-items: center; justify-content: center; }
.chat-row.mine .chat-avatar { background: var(--navy); color: #fff; }
.chat-main { min-width: 0; }
.chat-meta { display: flex; gap: 10px; color: var(--muted); font-size: 12px; margin-bottom: 4px; }
.chat-row.mine .chat-meta { justify-content: flex-end; }
.chat-bubble { border: 1px solid var(--border); background: #fff; border-radius: 6px; padding: 8px 12px; }
.chat-row.mine .chat-bubble { background: #e8f0f7; border-color: #c9dceb; }
.chat-bubble p { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.6; }
.chat-bubble .text-button { margin-top: 4px; }
.chat-composer { margin-top: 12px; border: 1px solid var(--border); border-radius: 6px; padding: 10px; background: var(--surface); }
.chat-compose-row { display: flex; gap: 10px; align-items: flex-end; }
.chat-compose-row textarea { flex: 1; resize: vertical; }
.chat-compose-row .button { flex: none; }
.chat-compose-hint { margin: 6px 0 0; }
.comment-editor { display: grid; gap: 8px; margin: 8px 0 14px; }
.refs-fieldset { border: 1px solid var(--border); border-radius: 4px; margin: 10px 0; padding: 8px 12px; }
.ref-option { display: flex; gap: 8px; align-items: flex-start; font-size: 14px; margin: 6px 0; }
.ref-option span { overflow-wrap: anywhere; }
.review-card { border: 1px solid var(--border); border-radius: 4px; padding: 14px 16px; margin: 12px 0; background: var(--surface); }
.review-head { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px; align-items: center; }
.review-kind { font-weight: 700; margin-right: 6px; }
.review-status { font-size: 12px; border-radius: 999px; padding: 1px 8px; border: 1px solid var(--border); margin-right: 6px; }
.status-open { color: #8a5a15; border-color: #c79a45; background: #fdf7e8; }
.status-passed { color: #1c5c34; border-color: #7dae8e; background: #eef7f0; }
.status-rejected, .status-superseded { color: #7a2c2c; border-color: #c99; background: #fbeeee; }
.mode-list { display: flex; gap: 6px; }
.mode-tag { font-size: 12px; border: 1px solid var(--border); border-radius: 999px; padding: 1px 8px; }
.review-evidence { margin: 8px 0; }
.diff-block { margin-top: 10px; }
.diff-block h3 { font-size: 14px; margin: 6px 0; }
.diff-field { font-size: 13px; color: var(--muted); margin: 8px 0 2px; }
.diff-line { line-height: 1.9; white-space: pre-wrap; overflow-wrap: anywhere; margin: 0; }
.diff-del { background: #f6dede; color: #7a2c2c; text-decoration: line-through; text-decoration-thickness: 1px; }
.diff-ins { background: #dff0e4; color: #1c5c34; text-decoration: none; }
.vote-row { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-top: 12px; }
.vote-button { border: 1px solid var(--border); background: var(--surface); border-radius: 4px; padding: 6px 18px; cursor: pointer; }
.vote-button.selected { background: var(--navy); color: #fff; border-color: var(--navy); }
.vote-button:disabled { cursor: not-allowed; opacity: 0.65; }
.inline-error { color: #7a2c2c; font-size: 13px; }
.status-hint { border-left: 3px solid #c79a45; background: #fdf7e8; padding: 6px 10px; font-size: 13px; }
</style>
