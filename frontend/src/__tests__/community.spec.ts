import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { defineComponent } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import {
  adminCommunityApi, communityApi,
  contributionProgressText,
  type AdminCommunityEntry, type CommunityCase, type CommunityDetail, type ContributionDetailView, type PendingContributionView, type RankView, type ReviewView,
} from '../api/community'
import { useAuthStore } from '../stores/auth'
import { communityExperienceApi } from '../api/communityExperience'
import { membershipApi } from '../api/membership'
import { csrf } from '../api/csrf'
import { http } from '../api/http'
import AppNav from '../components/AppNav.vue'
import ChatVoiceButton from '../components/ChatVoiceButton.vue'
import VoiceRecorder from '../components/VoiceRecorder.vue'
import appRouter from '../router'
import CommunityView from '../views/CommunityView.vue'
import CommunityDetailView from '../views/CommunityDetailView.vue'
import AdminCommunityView from '../views/AdminCommunityView.vue'

const Blank = defineComponent({ template: '<div />' })

const sampleCase: CommunityCase = {
  topicId: '42', versionId: '23', category: '刷单返利诈骗', text: '合成脱敏案例正文', reviewVerdict: 'PASS',
  stars: 4, missing: [], questions: [], visibility: 'COMMUNITY',
  sources: [{ id: '1', type: 'TESTIMONY', quote: '合成脱敏摘录' }], unsourced: false,
}

const sampleDetail: CommunityDetail = {
  ...sampleCase, sources: [
    { id: '1', type: 'TESTIMONY', quote: '合成脱敏摘录' },
    { id: '2', type: 'LINK', quote: '新闻报道：警方通报刷单返利骗局', url: 'https://news.example.com/report/2026-01' },
  ], likeCount: 5, commentCount: 12, liked: false,
}

function factReview(overrides: Partial<ReviewView> = {}): ReviewView {
  return {
    reviewId: '9', versionId: '23', frozenHash: 'a'.repeat(64), kind: 'FACT', scope: 'CASE', status: 'OPEN',
    evidence: [{ id: '1', type: 'TESTIMONY', quote: '合成脱敏摘录' }],
    diff: [{ field: '事实表述', before: '原案例只展示转账要求', after: '原案例只展示身份核对要求' }],
    effect: '用于案例事实归纳',
    openedAt: '2026-01-01T00:00:00Z', eligibleAt: '2026-01-02T00:00:00Z',
    minVoters: 3, minPercent: 80, forCount: 2, againstCount: 1, myVote: null,
    applicableModes: [], unsourced: false, ...overrides,
  }
}

function adaptationReview(overrides: Partial<ReviewView> = {}): ReviewView {
  return factReview({
    reviewId: '10', kind: 'ADAPTATION', scope: 'TEACHING', frozenHash: 'b'.repeat(64),
    applicableModes: ['WATCH', 'REVERSE'], unsourced: true,
    diff: [{ field: '教学演练模式', before: '仅单项演练', after: '增加观看模式与反向演练' }],
    effect: '用于教学改编评议', ...overrides,
  })
}

function rankRow(overrides: Partial<RankView> = {}): RankView {
  return {
    topicId: '42', rank: 1, category: '刷单返利诈骗', score: '87.00',
    participantCount7d: 12, commentCount7d: 5, adoptedSupplementCount7d: 2, likeCount7d: 9,
    lastDiscussionAt: '2026-01-01T00:00:00Z', asOf: '2026-01-01T00:00:00Z', ...overrides,
  }
}

function pendingRow(overrides: Partial<PendingContributionView> = {}): PendingContributionView {
  return {
    contributionId: '77', topicId: '42', versionId: '23', authorId: '7', status: 'QUEUED',
    authorName: '合成志愿者甲', category: 'TASK_REBATE', caseTitle: '刷单返利诈骗', caseText: '原案例：对方先承诺小额返利。',
    text: '补充事实：第三次任务开始要求垫付保证金。\n请核对付款顺序。',
    sources: [{ id: '1', type: 'TESTIMONY', quote: '合成依据：第三次付款记录。' }], sourceCommentId: null,
    errorCode: 'INVALID_MODEL_OUTPUT', retryable: true, createdAt: '2025-12-31T08:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z', ...overrides,
  }
}

function contributionRow(overrides: Partial<ContributionDetailView> = {}): ContributionDetailView {
  return {
    contributionId: '11', authorId: '7', versionId: '23', text: '补充事实：对方改用聊天软件联系。',
    status: 'QUEUED', jobStatus: 'QUEUED', errorCode: null, reviewIds: [],
    createdAt: '2026-01-01T00:00:00Z', ...overrides,
  }
}

function signedIn(userId = '7') {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore().account = { id: userId, username: `synthetic-${userId}`, role: 'USER' }
  return pinia
}

async function at(path: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/community', component: Blank }, { path: '/community/cases/:id', component: Blank },
      ...['/cases', '/cases/new', '/me'].map(path => ({ path, component: Blank }))],
  })
  await router.push(path); await router.isReady()
  return router
}

async function mountDetail() {
  vi.spyOn(communityApi, 'get').mockResolvedValue(sampleDetail)
  vi.spyOn(communityApi, 'comments').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'reviews').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [rankRow()], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community/cases/42')
  const view = mount(CommunityDetailView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  return view
}

beforeEach(() => {
  vi.spyOn(communityExperienceApi, 'list').mockResolvedValue([])
  localStorage.clear()
  vi.spyOn(communityApi, 'outcomeGroups').mockResolvedValue([])
  vi.spyOn(communityApi, 'contributions').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'notices').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'branches').mockResolvedValue({ items: [] })
})
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); vi.unstubAllGlobals() })

it('keeps submitted suggestions visible after reload and refreshes pending merges into linked reviews', async () => {
  const view = await mountDetail()
  const history = vi.mocked(communityApi.contributions).mockResolvedValue({ items: [contributionRow()] })
  await view.get('[data-testid="community-tab-contribute"]').trigger('click')
  await flushPromises()
  expect(view.get('[data-testid="community-contributions"]').isVisible()).toBe(true)
  expect(view.get('[data-testid="community-contribution-text"]').text()).toContain('改用聊天软件')
  expect(view.get('[data-testid="community-contribution-progress"]').text()).toContain('等待 AI')

  vi.useFakeTimers()
  await view.get('[data-testid="community-progress-refresh"]').trigger('click')
  await flushPromises()
  history.mockResolvedValue({ items: [contributionRow({ status: 'SUCCEEDED', jobStatus: 'SUCCEEDED', reviewIds: ['9'] })] })
  vi.mocked(communityApi.reviews).mockResolvedValue({ items: [factReview()] })
  await vi.advanceTimersByTimeAsync(3000)
  await flushPromises()
  expect(view.get('[data-testid="community-contribution-progress"]').text()).toContain('已生成 1 项')
  await view.get('[data-testid="community-contribution-review"]').trigger('click')
  await flushPromises()
  expect(view.get('[data-testid="community-panel-reviews"]').isVisible()).toBe(true)
  expect(view.get('[data-testid="community-review"]').text()).toContain('用于案例事实归纳')
  const calls = history.mock.calls.length
  view.unmount()
  await vi.advanceTimersByTimeAsync(6000)
  expect(history).toHaveBeenCalledTimes(calls)
})

it('shows verification, disputes, before/after text and a frozen complete candidate', async () => {
  vi.spyOn(communityApi, 'get').mockResolvedValue(sampleDetail)
  vi.spyOn(communityApi, 'comments').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  vi.spyOn(communityApi, 'reviews').mockResolvedValue({ items: [factReview({
    candidateText: '合成案例的案发日期改为12月2日。', publicationStatus: 'WAITING',
    diff: [{ field: '案例正文', before: '案发日期12月1日。', after: '案发日期12月2日。' }],
    assessment: { verification: 'CONFLICT', summary: '两个日期存在冲突，请区分案发和报道时间。',
      disputes: ['需要核对案发时间。'], webSearched: true, baseReviewId: null,
      webSources: [{ id: 'WEB1', type: 'LINK', quote: '合成公开通报', url: 'https://police.example.com/report' }] },
  })] })
  const router = await at('/community/cases/42?review=9')
  const view = mount(CommunityDetailView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  expect(view.get('[data-testid="community-panel-reviews"]').isVisible()).toBe(true)
  const report = view.get('[data-testid="community-review-verification"]')
  expect(report.text()).toContain('存在材料冲突')
  expect(report.text()).toContain('已执行联网检索')
  expect(report.text()).toContain('需要核对案发时间')
  expect(report.get('a').attributes('href')).toBe('https://police.example.com/report')
  expect(view.get('[data-testid="community-review-comparison"]').text()).toContain('案发日期12月1日')
  expect(view.get('[data-testid="community-review-comparison"]').text()).toContain('案发日期12月2日')
  expect(view.get('[data-testid="community-review-candidate"]').text()).toContain('合成案例的案发日期改为12月2日')
  expect(view.find('[data-testid="community-review-published"]').exists()).toBe(false)
  view.unmount()
})

it('notifies members about a candidate and marks only the opened notice as read', async () => {
  vi.mocked(communityApi.notices).mockResolvedValue({ items: [
    { noticeId: '11', topicId: '42', reviewId: '9', kind: 'CANDIDATE', read: false,
      caseTitle: '虚假返利任务要求垫付', createdAt: '2026-01-01T00:00:00Z' },
    { noticeId: '10', topicId: '43', reviewId: '8', kind: 'CANDIDATE', read: false,
      caseCategory: 'TASK_REBATE', createdAt: '2026-01-01T00:00:00Z' },
  ] })
  const read = vi.spyOn(communityApi, 'readNotice').mockResolvedValue(undefined)
  vi.spyOn(communityApi, 'review').mockResolvedValue(factReview())
  const view = await mountDetail()
  const [notice, unnamed] = view.findAll('[data-testid="community-notice"]')
  expect(notice.text()).toContain('虚假返利任务要求垫付 · 案例 #42 · 有新的评议')
  expect(unnamed.text()).toContain('刷单返利诈骗 · 案例 #43 · 有新的评议')
  expect(notice.get('a').attributes('href')).toBe('/community/cases/42?review=9')
  await notice.get('a').trigger('click')
  await flushPromises()
  expect(read).toHaveBeenCalledExactlyOnceWith('11')
  view.unmount()
})

it('refreshes an already-open review when its publication notice points to the same route', async () => {
  vi.spyOn(communityApi,'get').mockResolvedValue(sampleDetail)
  vi.spyOn(communityApi,'comments').mockResolvedValue({ items:[] })
  vi.spyOn(communityApi,'ranking').mockResolvedValue({ items:[],asOf:'2026-01-01T00:00:00Z' })
  vi.spyOn(communityApi,'reviews').mockResolvedValue({ items:[factReview()] })
  vi.mocked(communityApi.notices).mockResolvedValue({ items:[{ noticeId:'12',topicId:'42',reviewId:'9',kind:'PUBLISHED',read:false,createdAt:'2026-01-02T00:00:00Z' }] })
  vi.spyOn(communityApi,'readNotice').mockResolvedValue(undefined)
  const review = vi.spyOn(communityApi,'review').mockResolvedValue(factReview({ status:'PASSED',publicationStatus:'PUBLISHED',forCount:3 }))
  const router = await at('/community/cases/42?review=9')
  const view = mount(CommunityDetailView,{global:{plugins:[signedIn(),router]}})
  await flushPromises()
  expect(view.find('[data-testid="community-review-published"]').exists()).toBe(false)
  await view.get('[data-testid="community-notice"] a').trigger('click')
  await flushPromises()
  expect(review).toHaveBeenCalledWith('9')
  expect(view.findAll('[data-testid="community-review"]')).toHaveLength(1)
  expect(view.get('[data-testid="community-review-published"]').text()).toContain('修改已采纳')
  view.unmount()
})

it('shows the voted publication in community summaries while retaining the original case snapshot', async () => {
  vi.spyOn(communityApi,'list').mockResolvedValue({ items: [{ ...sampleCase, published: {
    reviewId: '19',text: '已通过集体投票的日期更正：12月2日。',publishedAt: '2026-01-02T00:00:00Z',
  } }] })
  vi.spyOn(communityApi,'ranking').mockResolvedValue({ items: [],asOf: '2026-01-02T00:00:00Z' })
  const router = await at('/community')
  const view = mount(CommunityView,{ global:{ plugins:[signedIn(),router] } })
  await flushPromises()
  const card = view.get('[data-testid="community-item"]')
  expect(card.text()).toContain('评议 #19 通过的版本')
  expect(card.text()).toContain('12月2日')
  expect(card.text()).not.toContain(sampleCase.text)
  view.unmount()
})

it('shows a saved suggestion with no candidate or a failed merge instead of promising a new review', async () => {
  const view = await mountDetail()
  vi.mocked(communityApi.contributions).mockResolvedValue({ items: [
    contributionRow({ status: 'SUCCEEDED', jobStatus: 'SUCCEEDED' }),
    contributionRow({ contributionId: '12', jobStatus: 'FAILED', errorCode: 'MODEL_OUTPUT_INVALID' }),
    contributionRow({ contributionId: '13', jobStatus: null, errorCode: 'INPUT_UNSAFE_PENDING' }),
  ] })
  await view.get('[data-testid="community-tab-reviews"]').trigger('click')
  await flushPromises()
  const progress = view.findAll('[data-testid="community-contribution-progress"]').map(row => row.text())
  expect(progress[0]).toContain('未发现可单独评议的具体改动')
  expect(progress[1]).toContain('需管理员重试')
  expect(progress[2]).toContain('待安全复核')
  expect(view.get('[data-testid="community-reviews-empty"]').text()).toContain('AI 生成具体候选后')
  expect(contributionProgressText(contributionRow({ errorCode: 'MERGE_FAILED' }))).toContain('自动重试')
  view.unmount()
})

it('loads older suggestions and opens their exact review even beyond the first review page', async () => {
  const view = await mountDetail()
  vi.mocked(communityApi.contributions)
    .mockResolvedValueOnce({ items: [contributionRow()], nextCursor: 'older-suggestions' })
    .mockResolvedValueOnce({ items: [contributionRow({ contributionId: '10', status: 'SUCCEEDED', jobStatus: 'SUCCEEDED', reviewIds: ['19'] })] })
  await view.get('[data-testid="community-tab-reviews"]').trigger('click')
  await flushPromises()
  await view.get('[data-testid="community-contributions-more"]').trigger('click')
  await flushPromises()
  expect(communityApi.contributions).toHaveBeenLastCalledWith('42', 'older-suggestions')
  const review = vi.spyOn(communityApi, 'review').mockResolvedValue(factReview({ reviewId: '19' }))
  await view.get('[data-testid="community-contribution-review"]').trigger('click')
  await flushPromises()
  expect(review).toHaveBeenCalledWith('19')
  expect(view.find('#community-review-19').exists()).toBe(true)
  view.unmount()
})

it('renders existing community card titles and the weighted 7-day ranking from the ranking API', async () => {
  vi.spyOn(communityApi, 'list').mockResolvedValue({
    items: [sampleCase, { ...sampleCase, topicId: '43', sources: [], unsourced: true }],
  })
  const ranking = vi.spyOn(communityApi, 'ranking').mockResolvedValue({
    items: [rankRow(), rankRow({ topicId: '43', rank: 2, score: '42.00', likeCount7d: 3 })],
    asOf: '2026-01-01T00:00:00Z',
  })
  const router = await at('/community')
  const view = mount(CommunityView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  expect(ranking).toHaveBeenCalledWith({ category: undefined })
  expect(view.findAll('[data-testid="community-item"]')).toHaveLength(2)
  expect(view.findAll('[data-testid="community-unsourced"]')).toHaveLength(1)
  expect(view.findAll('[data-testid="community-item"] h2').map(node => node.text())).toEqual(['刷单返利诈骗', '刷单返利诈骗'])
  expect(view.get('[data-testid="community-list"]').text()).not.toContain('#42')
  const note = view.get('[data-testid="community-ranking-note"]').text()
  expect(note).toContain('近 7 天')
  expect(note).toContain('独立有效投票人数 45%')
  expect(note).toContain('可见评论 25%')
  expect(note).toContain('明确补充 30%')
  expect(note).toContain('点赞仅展示，从不计分')
  expect(note).toContain('满分 100 分')
  const rows = view.findAll('[data-testid="community-ranking-row"]')
  expect(rows).toHaveLength(2)
  expect(rows[0].text()).toContain('#1')
  expect(rows[0].text()).toContain('87.00')
  expect(rows[0].text()).toContain('刷单返利诈骗')
  expect(rows[0].text()).not.toContain('#42')
  expect(rows[0].attributes('href')).toBe('/community/cases/42')
  expect(view.get('[data-testid="community-ranking"]').text()).toContain('点赞(不计分)')
  const scoreHelp = view.get('[data-testid="community-score-help"]')
  expect(scoreHelp.text()).toContain('总分')
  expect(scoreHelp.attributes('title')).toContain('满分 100 分')
  expect(scoreHelp.attributes('title')).toContain('45%')
  expect(scoreHelp.attributes('title')).toContain('25%')
  expect(scoreHelp.attributes('title')).toContain('30%')
})

it('shows the scenario title, real counters, heat/rank, like icon, news link and redacted evidence excerpts', async () => {
  const view = await mountDetail()
  expect(view.get('[data-testid="community-case-title"]').text()).toBe('刷单返利诈骗')
  expect(view.get('[data-testid="community-like-count"]').text()).toBe('5')
  expect(view.get('[data-testid="community-comment-count"]').text()).toContain('12')
  expect(view.get('[data-testid="community-heat"]').text()).toContain('87.00')
  expect(view.get('[data-testid="community-rank"]').text()).toContain('#1')
  const news = view.get('[data-testid="community-news-link"]')
  expect(news.attributes('href')).toBe('https://news.example.com/report/2026-01')
  expect(news.attributes('target')).toBe('_blank')
  expect(view.findAll('[data-testid="community-evidence-item"]')).toHaveLength(2)
  expect(view.get('[data-testid="community-other-evidence"]').text()).toContain('不提供原图')
  expect(view.get('[data-testid="community-case-info-toggle"]').text()).toBe('收起')
  await view.get('[data-testid="community-case-info-toggle"]').trigger('click')
  expect(view.get('[data-testid="community-case-info-toggle"]').text()).toBe('展开')

  const like = vi.spyOn(communityApi, 'setLike').mockResolvedValue({ active: true, count: 6 })
  await view.get('[data-testid="community-like"]').trigger('click')
  await flushPromises()
  expect(like).toHaveBeenCalledWith('42', true)
  expect(view.get('[data-testid="community-like-count"]').text()).toBe('6')
  expect(view.get('[data-testid="community-like"]').attributes('aria-pressed')).toBe('true')
})

it('hides the news block when the admitted version has no public news link, with case info expanded first', async () => {
  vi.spyOn(communityApi, 'get').mockResolvedValue({
    ...sampleDetail,
    sources: [{ id: '1', type: 'TESTIMONY', quote: '合成脱敏摘录' }],
  })
  vi.spyOn(communityApi, 'comments').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'reviews').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [rankRow()], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community/cases/42')
  const view = mount(CommunityDetailView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  expect(view.find('[data-testid="community-news"]').exists()).toBe(false)
  expect(view.find('[data-testid="community-news-empty"]').exists()).toBe(false)
  expect(view.get('[data-testid="community-case-info-toggle"]').text()).toBe('收起')
  expect(view.get('[data-testid="community-case-text"]').isVisible()).toBe(true)
})

it('posts newest-first comments, loads older pages, and forwards only the author own comment into a suggestion', async () => {
  vi.stubGlobal('crypto', { getRandomValues: (bytes: Uint8Array) => bytes.fill(0xff) })
  vi.spyOn(communityApi, 'get').mockResolvedValue(sampleDetail)
  const comments = vi.spyOn(communityApi, 'comments')
    .mockResolvedValueOnce({ items: [
      { commentId: '6', authorId: '8', authorUsername: '志愿者阿青', text: '他人最新评论', createdAt: '2026-01-02T00:00:00Z' },
      { commentId: '5', authorId: '7', authorUsername: '志愿者小方', text: '本人同案评论', createdAt: '2026-01-01T00:00:00Z' },
    ], nextCursor: 'older-1' })
    .mockResolvedValueOnce({ items: [
      { commentId: '4', authorId: '9', text: '更早的评论', createdAt: '2025-12-31T00:00:00Z' },
    ] })
  vi.spyOn(communityApi, 'reviews').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [rankRow()], asOf: '2026-01-01T00:00:00Z' })
  const created = vi.spyOn(communityApi, 'addComment').mockResolvedValue(
    { commentId: '7', authorId: '7', text: '刚刚发表的讨论', createdAt: '2026-01-03T00:00:00Z' })
  const contribute = vi.spyOn(communityApi, 'contribute').mockResolvedValue({
    contributionId: '11', jobId: '3', status: 'QUEUED' })
  const router = await at('/community/cases/42')
  const view = mount(CommunityDetailView, { global: { plugins: [signedIn(), router], stubs: { teleport: true } } })
  await flushPromises()

  await view.get('[data-testid="community-tab-discussion"]').trigger('click')
  const panel = view.get('[data-testid="community-panel-discussion"]').html()
  expect(panel.indexOf('community-chat-stream')).toBeLessThan(panel.indexOf('community-comment-input'))
  expect(view.findAll('[data-testid="community-comment"]')).toHaveLength(2)
  // group-chat convention: the stream keeps the oldest message on top and the newest at the bottom
  expect(view.findAll('[data-testid="community-comment"]')[0].text()).toContain('本人同案评论')
  expect(view.findAll('[data-testid="community-comment"]')[1].text()).toContain('他人最新评论')
  expect(view.findAll('.chat-meta span').map(item => item.text())).toEqual(['我', '志愿者阿青'])
  const other = view.findAll('[data-testid="community-comment-bubble"]')[1]
  await other.get('p').trigger('click')
  await other.trigger('contextmenu')
  expect(view.find('[data-testid="community-forward"]').exists()).toBe(false)
  await view.get('[data-testid="community-comment-input"]').setValue('刚刚发表的讨论')
  await view.get('[data-testid="community-comment-submit"]').trigger('click')
  await flushPromises()
  expect(created).toHaveBeenCalledWith('42', '刚刚发表的讨论')
  expect(view.findAll('[data-testid="community-comment"]')).toHaveLength(3)
  expect(view.findAll('[data-testid="community-comment"]')[2].text()).toContain('刚刚发表的讨论')
  expect(view.get('[data-testid="community-comment-count"]').text()).toContain('13')

  await view.get('[data-testid="community-comments-more"]').trigger('click')
  await flushPromises()
  expect(comments).toHaveBeenLastCalledWith('42', 'older-1')
  expect(view.findAll('[data-testid="community-comment"]')).toHaveLength(4)
  expect(view.findAll('[data-testid="community-comment"]')[0].text()).toContain('更早的评论')

  await view.get('[data-testid="community-tab-discussion"]').trigger('click')
  // the newest own comment sits at the bottom of the group-chat stream
  const own = view.findAll('[data-testid="community-comment-bubble"]').at(-1)!
  await own.trigger('click')
  expect(view.find('[data-testid="community-forward"]').exists()).toBe(false)
  await own.trigger('contextmenu', { clientX: 120, clientY: 80 })
  await view.get('[data-testid="community-forward"]').trigger('keydown', { key: 'Escape' })
  expect(view.find('[data-testid="community-forward"]').exists()).toBe(false)
  await own.trigger('contextmenu')
  await view.get('[data-testid="community-forward"]').trigger('click')
  await flushPromises()
  expect(view.get('[data-testid="community-panel-contribute"]').attributes('style')).not.toContain('display: none')
  const hint = view.get('[data-testid="community-contribution-hint"]').text()
  expect(hint).toContain('案例少了什么，或哪里写错了')
  expect(hint).toContain('提交建议不会直接修改原案例')
  await view.get('[data-testid="community-contribution-input"]').setValue('补充说明：合成更正')
  await view.get('[data-testid="community-contribution-submit"]').trigger('click')
  await flushPromises()
  expect(contribute).toHaveBeenCalledWith('42', {
    baseVersionId: '23', text: '补充说明：合成更正', sourceRefs: [], sourceCommentId: '7',
    requestKey: 'ffffffff-ffff-4fff-bfff-ffffffffffff',
  })
  expect(view.get('[data-testid="community-contribution-status"]').text()).toContain('QUEUED')
})

it('posts a playable discussion recording and inserts dictation into the editable draft', async () => {
  const view = await mountDetail()
  const postForm = vi.spyOn(http, 'postForm').mockResolvedValue({
    commentId: '8', authorId: '7', authorUsername: 'synthetic-7', text: '', durationMs: 1750, createdAt: '2026-01-01T00:00:00Z',
  })
  const postText = vi.spyOn(communityApi, 'addComment')
  const play = vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue(undefined)
  const pause = vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  await view.get('[data-testid="community-tab-discussion"]').trigger('click')
  const input = view.get<HTMLTextAreaElement>('[data-testid="community-comment-input"]')
  await input.setValue('前文后文')
  input.element.setSelectionRange(2, 2)
  const recorder = view.getComponent(VoiceRecorder)
  expect(recorder.props('purpose')).toBe('DISCUSSION')
  const actions = view.get('.chat-send-actions')
  expect(actions.get('button[aria-label="语音输入"]').find('svg').exists()).toBe(true)
  expect(actions.get('[data-testid="community-comment-submit"]').text()).toBe('发送')
  recorder.vm.$emit('transcribed', '转写')
  await flushPromises()
  expect(input.element.value).toBe('前文转写后文')
  expect(postText).not.toHaveBeenCalled()

  await view.getComponent(ChatVoiceButton).props('send')('audio-key', new Blob(['audio'], { type: 'audio/ogg' }))
  const [path, form] = postForm.mock.calls[0]
  expect(path).toBe('/cases/42/comments/voice')
  expect(form.get('requestKey')).toBe('audio-key')
  expect(form.get('audio')).toBeInstanceOf(File)
  expect(input.element.value).toBe('前文转写后文')
  const bubble = view.get('[aria-label="播放语音，2 秒"]')
  await bubble.trigger('click')
  expect(play).toHaveBeenCalledTimes(1)
  expect(view.get('audio').attributes('src')).toContain('/cases/42/comments/8/voice')
  await bubble.trigger('click')
  expect(pause).toHaveBeenCalledTimes(1)
  view.unmount()
})

it('renders word-level diffs without the frozen hash and withdraws a vote by clicking the same position again', async () => {
  vi.spyOn(communityApi, 'get').mockResolvedValue(sampleDetail)
  vi.spyOn(communityApi, 'comments').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'reviews').mockResolvedValue({ items: [factReview({ myVote: 'FOR' }), adaptationReview()] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [rankRow()], asOf: '2026-01-01T00:00:00Z' })
  const withdraw = vi.spyOn(communityApi, 'withdrawVote').mockResolvedValue(factReview({ myVote: null, forCount: 1 }))
  const vote = vi.spyOn(communityApi, 'vote').mockResolvedValue(adaptationReview({ myVote: 'AGAINST' }))
  const router = await at('/community/cases/42')
  const view = mount(CommunityDetailView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()

  await view.get('[data-testid="community-tab-reviews"]').trigger('click')
  const cards = view.findAll('[data-testid="community-review"]')
  expect(cards).toHaveLength(2)
  // changes are highlighted in place: deleted text struck through, added text marked
  expect(cards[0].findAll('[data-testid="community-diff-del"]').length).toBeGreaterThan(0)
  expect(cards[0].findAll('[data-testid="community-diff-ins"]').length).toBeGreaterThan(0)
  expect(cards[1].findAll('[data-testid="community-review-mode"]').map(node => node.text())).toEqual(['观看模式', '反向演练'])
  expect(view.get('[data-testid="community-panel-reviews"]').text()).not.toContain('a'.repeat(64))
  expect(view.get('[data-testid="community-my-vote"]').text()).toContain('你已投赞成')

  // clicking the already selected position withdraws the vote; a different position casts a new vote
  await cards[0].get('[data-testid="community-vote-for"]').trigger('click')
  await flushPromises()
  expect(withdraw).toHaveBeenCalledWith('9', 'a'.repeat(64))
  expect(view.get('[data-testid="community-my-vote"]').text()).toContain('你尚未投票')
  await cards[1].get('[data-testid="community-vote-against"]').trigger('click')
  await flushPromises()
  expect(vote).toHaveBeenCalledWith('10', { frozenHash: 'b'.repeat(64), position: 'AGAINST' })
  expect(view.findAll('[data-testid="community-review"]')[1].text()).toContain('你已投反对')
})

it('disables vote buttons for a closed review but still shows its result and threshold', async () => {
  vi.spyOn(communityApi, 'get').mockResolvedValue(sampleDetail)
  vi.spyOn(communityApi, 'comments').mockResolvedValue({ items: [] })
  vi.spyOn(communityApi, 'reviews').mockResolvedValue({ items: [
    factReview({ status: 'PASSED', myVote: 'FOR', forCount: 3 }),
  ] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [rankRow()], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community/cases/42')
  const view = mount(CommunityDetailView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  await view.get('[data-testid="community-tab-reviews"]').trigger('click')
  const card = view.get('[data-testid="community-review"]')
  expect(card.text()).toContain('已通过')
  expect(card.text()).toContain('3 人 / 80%')
  await expect(card.get('[data-testid="community-vote-for"]').trigger('click')).resolves.not.toThrow()
  expect(card.get('[data-testid="community-vote-for"]').attributes('disabled')).toBeDefined()
})

it('shows the admin weighted ranking and pending contributions with a retry action', async () => {
  const ranking = vi.spyOn(adminCommunityApi, 'ranking').mockResolvedValue({
    items: [rankRow()], asOf: '2026-01-01T00:00:00Z',
  })
  const pending = vi.spyOn(adminCommunityApi, 'pending').mockResolvedValue([pendingRow()])
  const retry = vi.spyOn(adminCommunityApi, 'retry').mockResolvedValue({ contributionId: '77', jobId: '3', status: 'QUEUED' })
  const router = await at('/community')
  const view = mount(AdminCommunityView, { global: { plugins: [signedIn('13'), router] } })
  await flushPromises()

  expect(ranking).toHaveBeenCalledWith({ category: undefined })
  expect(pending).toHaveBeenCalled()
  const page = view.get('[data-testid="admin-community"]').text()
  expect(page).toContain('独立有效投票人数 45%')
  expect(page).toContain('可见评论 25%')
  expect(page).toContain('明确补充 30%')
  expect(page).toContain('点赞仅展示，从不计分')
  expect(page).not.toContain('最终排序口径尚未确认')
  const table = view.get('[data-testid="admin-community-table"]').text()
  expect(table).toContain('名次')
  expect(table).toContain('独立投票')
  expect(table).toContain('采纳补充')
  expect(table).toContain('点赞(不计分)')
  expect(table).toContain('总分')
  const firstRow = view.findAll('[data-testid="admin-community-row"]')[0]
  expect(firstRow.findAll('span')[0].text()).toBe('1')
  expect(firstRow.findAll('span')[1].text()).toBe('刷单返利诈骗(#42)')
  expect(table).toContain('87.00')
  expect(view.get('[data-testid="admin-ranking-note"]').text()).toContain('45%')

  const pendingTable = view.get('[data-testid="admin-pending-table"]').text()
  expect(pendingTable).toContain('补充建议 77')
  expect(pendingTable).toContain('刷单返利诈骗(#42)')
  expect(view.get('[data-testid="admin-pending-status"]').text()).toBe('待重新归并')
  expect(view.get('[data-testid="admin-pending-author"]').text()).toBe('合成志愿者甲（编号 7）')
  expect(view.get('[data-testid="admin-pending-case-text"]').text()).toBe('原案例：对方先承诺小额返利。')
  expect(view.get('[data-testid="admin-pending-text"]').text()).toBe(pendingRow().text)
  expect(view.get('[data-testid="admin-pending-sources"]').text()).toContain('第三次付款记录')
  expect(view.get('[data-testid="admin-pending-reason"]').text()).toContain('候选未通过系统校验')
  expect(pendingTable).toContain('提交时间')
  expect(pendingTable).toContain('2025/12/31')
  expect(pendingTable).not.toContain('INVALID_MODEL_OUTPUT')
  expect(pendingTable).not.toContain('查看技术信息')
  expect(pendingTable).not.toContain('基础版本')

  await view.get('[data-testid="admin-pending-retry"]').trigger('click')
  await flushPromises()
  expect(retry).toHaveBeenCalledWith('77')
  expect(pending).toHaveBeenCalledTimes(2)
  expect(view.get('[data-testid="admin-pending-note"]').text()).toContain('77')
})

it('shows admin records with friendly statuses and complete case names', async () => {
  vi.spyOn(adminCommunityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  vi.spyOn(adminCommunityApi, 'pending').mockResolvedValue([])
  const records = vi.spyOn(adminCommunityApi, 'records').mockImplementation(async section => {
    const rows: Record<string, AdminCommunityEntry[]> = {
      cases: [{ id: '42', topicId: '42', title: '虚假投资理财诈骗', caseTitle: '虚假投资理财诈骗', status: 'VISIBLE', detail: '案例正文', at: '2026-01-01T00:00:00Z' }],
      proposals: [{ id: '11', topicId: '42', title: '提议 #11', caseTitle: '虚假投资理财诈骗', status: 'QUEUED', detail: '提交者：合成志愿者甲\n建议内容：补充事实', at: '2026-01-01T00:00:00Z' }],
      reviews: [{ id: '9', topicId: '42', title: 'INITIAL · 80%', caseTitle: '虚假投资理财诈骗', status: 'PASSED', detail: '评议作用：通过后作为主分支的创作基础', at: '2026-01-01T00:00:00Z' }],
      branches: [{ id: '5', topicId: '42', title: '主分支', caseTitle: '虚假投资理财诈骗', status: 'ACTIVE', detail: '分支说明：日常维护', at: '2026-01-01T00:00:00Z' }],
    }
    return rows[section] ?? []
  })
  const router = await at('/community')
  const view = mount(AdminCommunityView, { global: { plugins: [signedIn('13'), router] } })
  await flushPromises()
  const open = async (label: string) => {
    const button = view.findAll('button').find(item => item.text() === label)
    expect(button).toBeTruthy()
    await button!.trigger('click')
    await flushPromises()
  }

  await open('案例管理')
  expect(records).toHaveBeenLastCalledWith('cases', undefined)
  expect(view.text()).toContain('虚假投资理财诈骗(#42)')
  expect(view.text()).toContain('公开展示')
  expect(view.text()).not.toContain('VISIBLE')
  expect(view.text()).not.toContain('案例 #42')

  await open('修改提议')
  expect(view.text()).toContain('修改提议 11')
  expect(view.text()).toContain('排队处理中')
  expect(view.text()).not.toContain('提议 #11')
  expect(view.text()).not.toContain('QUEUED')
  expect(view.text()).toContain('虚假投资理财诈骗(#42)')

  await open('评议记录')
  expect(view.text()).toContain('初始确认（通过门槛 80%）')
  expect(view.text()).toContain('已通过')
  expect(view.text()).not.toContain('INITIAL')
  expect(view.text()).not.toContain('PASSED')

  await open('分支管理')
  expect(view.text()).toContain('主分支')
  expect(view.text()).toContain('使用中')
  expect(view.text()).not.toContain('ACTIVE')
  expect(view.text()).toContain('虚假投资理财诈骗(#42)')
})

it('explains why a suggestion without a retryable job needs review and keeps submitted text as plain text', async () => {
  vi.spyOn(adminCommunityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  vi.spyOn(adminCommunityApi, 'pending').mockResolvedValue([
    pendingRow({ retryable: false, errorCode: 'INPUT_UNSAFE_PENDING', text: '该内容待安全复核，暂不展示', sources: [], caseText: null }),
    pendingRow({ contributionId: '78', text: '<script>合成脚本</script>', sourceCommentId: '21' }),
  ])
  const retry = vi.spyOn(adminCommunityApi, 'retry')
  const router = await at('/community')
  const view = mount(AdminCommunityView, { global: { plugins: [signedIn('13'), router] } })
  await flushPromises()
  const rows = view.findAll('[data-testid="admin-pending-row"]')
  expect(rows[0].get('[data-testid="admin-pending-status"]').text()).toBe('待安全复核')
  expect(rows[0].get('[data-testid="admin-pending-unavailable"]').text()).toContain('去除隐私后重新提交')
  expect(rows[0].find('[data-testid="admin-pending-retry"]').exists()).toBe(false)
  expect(rows[0].text()).toContain('固定版本的社区内容暂不可用')
  expect(rows[0].text()).toContain('未引用案例中的来源材料')
  expect(rows[1].get('[data-testid="admin-pending-text"]').text()).toBe('<script>合成脚本</script>')
  expect(rows[1].find('script').exists()).toBe(false)
  expect(rows[1].text()).toContain('讨论 21')
  expect(retry).not.toHaveBeenCalled()
})

it('keeps an older pending response readable while new detail fields are unavailable', async () => {
  vi.spyOn(adminCommunityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  vi.spyOn(adminCommunityApi, 'pending').mockResolvedValue([
    pendingRow({ authorName: undefined, text: undefined, sources: undefined, retryable: undefined }),
  ])
  const router = await at('/community')
  const view = mount(AdminCommunityView, { global: { plugins: [signedIn('13'), router] } })
  await flushPromises()
  expect(view.get('[data-testid="admin-pending-author"]').text()).toContain('编号 7')
  expect(view.get('[data-testid="admin-pending-text"]').text()).toBe('建议正文暂未载入。')
  expect(view.get('[data-testid="admin-pending-status"]').text()).toBe('详情待加载')
  expect(view.get('[data-testid="admin-pending-unavailable"]').text()).not.toContain('没有可重试的归并任务')
  expect(view.text()).not.toContain('未引用案例中的来源材料')
})

it('lets administrators review held content with a reason before releasing it back to candidate generation', async () => {
  vi.spyOn(adminCommunityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  vi.spyOn(adminCommunityApi, 'pending').mockResolvedValue([pendingRow({ errorCode: 'CONTENT_REVIEW_REQUIRED', retryable: false, processingNote: '措辞是否有侮辱性需要复核。' })])
  const moderate = vi.spyOn(adminCommunityApi, 'moderate').mockResolvedValue(undefined)
  const router = await at('/community')
  const view = mount(AdminCommunityView, { global: { plugins: [signedIn('13'), router] } })
  await flushPromises()
  await view.get('[data-testid="admin-moderation-approve"]').trigger('click')
  expect(moderate).not.toHaveBeenCalled()
  expect(view.get('[data-testid="admin-pending-error"]').text()).toContain('复核说明')
  await view.get('[data-testid="admin-moderation-reason"]').setValue('这是正常的案例讨论，没有攻击特定个人。')
  await view.get('[data-testid="admin-moderation-approve"]').trigger('click')
  await flushPromises()
  expect(moderate).toHaveBeenCalledWith('77','APPROVE','这是正常的案例讨论，没有攻击特定个人。')
  expect(view.get('[data-testid="admin-pending-note"]').text()).toContain('交成员投票')
})

it.each([
  ['the feed is empty', []],
  ['the feed only contains categories and case text', [
    sampleCase,
    { ...sampleCase, topicId: '43' },
    { ...sampleCase, topicId: '44', category: '客服退款', text: '任何案例正文都不是场景名称的依据' },
  ]],
] as const)('keeps the community filters available when %s', async (_description, cases) => {
  const list = vi.spyOn(communityApi, 'list').mockResolvedValue({ items: [...cases] })
  const ranking = vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community')
  const view = mount(CommunityView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  const filters = view.get('[aria-label="按原案例筛选"]').findAll('button')
  expect(filters.map(button => button.text())).toEqual(['全部', '热门', '最新'])
  const personal = view.get('[aria-label="我的案例筛选"]').findAll('button')
  expect(personal.map(button => button.text())).toEqual(['待完善', '待我投票', '我参与的'])
  expect(filters[0].attributes('aria-pressed')).toBe('true')
  expect(view.findAll('[data-testid="community-item"]')).toHaveLength(cases.length)
  expect(list).toHaveBeenCalledExactlyOnceWith(undefined, undefined, undefined, 'ALL')
  expect(ranking).toHaveBeenCalledExactlyOnceWith({ category: undefined })
  await filters[1].trigger('click')
  await flushPromises()
  expect(ranking).toHaveBeenCalledTimes(2)
  const empty = view.get('[data-testid="community-ranking-empty"]')
  expect(empty.text()).toContain('案例通过首次评议后才有资格上榜')
  await empty.get('button').trigger('click')
  await flushPromises()
  expect(filters[0].attributes('aria-pressed')).toBe('true')
  expect(view.findAll('[data-testid="community-item"]')).toHaveLength(cases.length)
})

it('loads available case types, saves up to 15 shortcuts, and keeps other types selectable', async () => {
  const discoveredTypes = Array.from({ length: 100 }, (_, index) => `合成类型 ${index + 1}`)
  const caseTypes = vi.spyOn(communityApi, 'caseTypes').mockResolvedValue([
    '刷单返利诈骗', '虚假投资理财诈骗', '冒充亲友借款诈骗', '冒充公检法诈骗', ...discoveredTypes,
  ])
  const list = vi.spyOn(communityApi, 'list').mockResolvedValue({ items: [sampleCase] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community')
  const pinia = signedIn()
  const view = mount(CommunityView, { global: { plugins: [pinia, router] } })
  await flushPromises()
  const dialog = view.get('dialog')
  dialog.element.showModal = vi.fn()
  dialog.element.close = vi.fn()
  const action = (label: string) => view.findAll('button').find(button => button.text() === label)!

  await action('自定义').trigger('click')
  await flushPromises()
  expect(caseTypes).toHaveBeenCalledTimes(1)
  const boxes = dialog.findAll('input[type="checkbox"]')
  expect(boxes).toHaveLength(104)
  for (const box of boxes.slice(4, 15)) await box.setValue(true)
  await boxes[15].setValue(true)
  expect(dialog.text()).toContain('已选满 15 个类型')
  expect((boxes[15].element as HTMLInputElement).checked).toBe(false)
  await action('保存').trigger('click')
  expect(view.get('[data-testid="community-type-scroll"]').findAll('button')).toHaveLength(16)
  expect(JSON.parse(localStorage.getItem('community-pinned-types:7')!)).toHaveLength(15)

  await action('待完善').trigger('click')
  await action('其他').trigger('click')
  await dialog.get('input[type="search"]').setValue('合成类型 100')
  await action('合成类型 100').trigger('click')
  expect(list).toHaveBeenLastCalledWith('合成类型 100', undefined, undefined, 'NEEDS_WORK')
  view.unmount()

  const reloaded = mount(CommunityView, { global: { plugins: [pinia, router] } })
  await flushPromises()
  expect(reloaded.get('[data-testid="community-type-scroll"]').findAll('button')).toHaveLength(16)
  reloaded.unmount()
})

it('selects approved case groups by ID independently of discussion pagination', async () => {
  vi.mocked(communityApi.outcomeGroups).mockResolvedValue([
    { topicId: '81', title: '合成记录甲', outcomes: [{ reviewId: '1', title: '时间核对' }] },
    { topicId: '82', title: '合成记录甲', outcomes: [
      { reviewId: '2', title: '日期补充' }, { reviewId: '3', title: '来源说明' },
    ] },
    { topicId: '83', title: '合成记录乙', outcomes: [] },
  ])
  const list = vi.spyOn(communityApi, 'list')
    .mockResolvedValueOnce({ items: [sampleCase], nextCursor: 'discussion-page-2' })
    .mockResolvedValueOnce({ items: [{ ...sampleCase, topicId: '84' }] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community')
  const view = mount(CommunityView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()

  const chips = view.findAll('[data-testid="community-case-filter"]')
  const outcomeTitles = () => view.findAll('[data-testid="community-outcome"]').map(card => card.text())
  expect(chips.map(chip => chip.text())).toEqual(['合成记录甲', '合成记录甲', '合成记录乙'])
  expect(outcomeTitles()).toEqual(['时间核对', '日期补充', '来源说明'])
  await chips[0].trigger('click')
  expect(outcomeTitles()).toEqual(['时间核对'])
  await chips[1].trigger('click')
  expect(outcomeTitles()).toEqual(['日期补充', '来源说明'])
  expect(view.get('[data-testid="community-outcome-group"] a').attributes('href')).toBe('/community/cases/82')
  await chips[2].trigger('click')
  expect(outcomeTitles()).toEqual([])
  expect(view.get('[data-testid="community-outcomes-empty"]').text()).toContain('没有保留结果')
  expect(view.get('[data-testid="community-outcome-group"] a').attributes('href')).toBe('/community/cases/83')

  await view.get('[data-testid="community-category-all"]').trigger('click')
  await view.get('[data-testid="community-more"]').trigger('click')
  await flushPromises()
  expect(list).toHaveBeenLastCalledWith(undefined, 'discussion-page-2', undefined, 'ALL')
  expect(view.findAll('[data-testid="community-item"]')).toHaveLength(2)
  expect(view.findAll('[data-testid="community-case-filter"]')).toHaveLength(3)
  expect(communityApi.outcomeGroups).toHaveBeenCalledTimes(1)
})

it('keeps the legacy discussion entry when approved outcome groups fail to load', async () => {
  vi.mocked(communityApi.outcomeGroups).mockRejectedValueOnce(new Error('合成读取失败'))
  vi.spyOn(communityApi, 'list').mockResolvedValue({ items: [sampleCase] })
  vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community')
  const view = mount(CommunityView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  expect(view.get('[data-testid="community-outcomes-error"]').text()).toContain('合成读取失败')
  expect(view.get('[data-testid="community-item"]').attributes('href')).toBe('/community/cases/42')
  await view.get('[data-testid="community-outcomes-error"] button').trigger('click')
  await flushPromises()
  expect(view.find('[data-testid="community-outcomes-error"]').exists()).toBe(false)
})

it('keeps merged routes and restricts the community nav and direct entry to active volunteers', async () => {
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  const pinia = signedIn('6')
  const auth = useAuthStore()
  auth.ready = true
  const membership = vi.spyOn(membershipApi, 'mine')
    .mockResolvedValue({ userId: '6', status: 'NONE', version: '0' })
  await appRouter.push('/home')
  const view = mount(AppNav, { global: { plugins: [pinia, appRouter] } })
  try {
    await flushPromises()
    expect(view.get('nav').text()).not.toContain('志愿者社区')
    await appRouter.push('/community')
    expect(appRouter.currentRoute.value.path).toBe('/home')
    await appRouter.push('/community/cases/42')
    expect(appRouter.currentRoute.value.path).toBe('/home')
    await appRouter.push('/cases')
    expect(appRouter.currentRoute.value.path).toBe('/cases')

    membership.mockResolvedValue({ userId: '7', status: 'ACTIVE', version: '1' })
    auth.account = { id: '7', username: 'synthetic-7', role: 'USER' }
    await flushPromises()
    expect(view.get('[data-testid="nav-community"]').attributes('href')).toBe('/community')
    expect(view.find('a[href="/me"]').exists()).toBe(true)
    await appRouter.push('/community/cases/42')
    expect(appRouter.currentRoute.value.path).toBe('/community/cases/42')
    await appRouter.push('/configuration/reverse')
    expect(appRouter.currentRoute.value.path).toBe('/configuration/reverse')
    membership.mockResolvedValue({ userId: '8', status: 'SUSPENDED', version: '2' })
    auth.account = { id: '8', username: 'synthetic-8', role: 'USER' }
    await flushPromises()
    expect(view.get('nav').text()).not.toContain('志愿者社区')
    await appRouter.push('/community/cases/42')
    expect(appRouter.currentRoute.value.path).toBe('/home')
  } finally {
    view.unmount()
  }
})

it('sends the community vote withdrawal with its JSON binding and CSRF token', async () => {
  const token = vi.spyOn(csrf, 'ensure').mockResolvedValue('synthetic-csrf')
  const fetcher = vi.fn().mockResolvedValue({ ok: true, json: async () => ({ code: 'OK', data: factReview() }) })
  vi.stubGlobal('fetch', fetcher)
  const hash = 'a'.repeat(64)
  await communityApi.withdrawVote('9', hash)
  expect(token).toHaveBeenCalledOnce()
  expect(fetcher).toHaveBeenCalledWith(expect.stringContaining('/reviews/9/vote'), expect.objectContaining({
    method: 'DELETE',
    headers: expect.objectContaining({ 'X-CSRF-TOKEN': 'synthetic-csrf', 'Content-Type': 'application/json' }),
    body: JSON.stringify({ frozenHash: hash }),
  }))
})
