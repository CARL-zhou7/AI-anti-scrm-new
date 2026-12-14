import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { defineComponent } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import {
  adminCommunityApi, communityApi,
  type CommunityCase, type CommunityDetail, type PendingContributionView, type RankView, type ReviewView,
} from '../api/community'
import { useAuthStore } from '../stores/auth'
import { membershipApi } from '../api/membership'
import { csrf } from '../api/csrf'
import AppNav from '../components/AppNav.vue'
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
    errorCode: 'AI_MERGE_FAILED', updatedAt: '2026-01-01T00:00:00Z', ...overrides,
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
    routes: [{ path: '/community', component: Blank }, { path: '/community/cases/:id', component: Blank }],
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
  localStorage.clear()
  vi.spyOn(communityApi, 'outcomeGroups').mockResolvedValue([])
})
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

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
  vi.stubGlobal('crypto', { randomUUID: () => '00000000-0000-4000-8000-000000000002' })
  vi.spyOn(communityApi, 'get').mockResolvedValue(sampleDetail)
  const comments = vi.spyOn(communityApi, 'comments')
    .mockResolvedValueOnce({ items: [
      { commentId: '6', authorId: '8', text: '他人最新评论', createdAt: '2026-01-02T00:00:00Z' },
      { commentId: '5', authorId: '7', text: '本人同案评论', createdAt: '2026-01-01T00:00:00Z' },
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
  const view = mount(CommunityDetailView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()

  await view.get('[data-testid="community-tab-discussion"]').trigger('click')
  const panel = view.get('[data-testid="community-panel-discussion"]').html()
  expect(panel.indexOf('community-chat-stream')).toBeLessThan(panel.indexOf('community-comment-input'))
  expect(view.findAll('[data-testid="community-comment"]')).toHaveLength(2)
  // group-chat convention: the stream keeps the oldest message on top and the newest at the bottom
  expect(view.findAll('[data-testid="community-comment"]')[0].text()).toContain('本人同案评论')
  expect(view.findAll('[data-testid="community-comment"]')[1].text()).toContain('他人最新评论')
  // only the current author's own comment can be forwarded
  expect(view.findAll('[data-testid="community-forward"]')).toHaveLength(1)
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
  await view.findAll('[data-testid="community-forward"]').at(-1)!.trigger('click')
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
    requestKey: '00000000-0000-4000-8000-000000000002',
  })
  expect(view.get('[data-testid="community-contribution-status"]').text()).toContain('QUEUED')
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
  expect(table).toContain('#1')
  expect(table).toContain('87.00')
  expect(view.get('[data-testid="admin-ranking-note"]').text()).toContain('45%')

  const pendingTable = view.get('[data-testid="admin-pending-table"]').text()
  expect(pendingTable).toContain('#77')
  expect(pendingTable).toContain('QUEUED')
  expect(pendingTable).toContain('待处理')
  expect(pendingTable).toContain('AI_MERGE_FAILED')

  await view.get('[data-testid="admin-pending-retry"]').trigger('click')
  await flushPromises()
  expect(retry).toHaveBeenCalledWith('77')
  expect(pending).toHaveBeenCalledTimes(2)
  expect(view.get('[data-testid="admin-pending-note"]').text()).toContain('77')
})

it.each([
  ['the feed is empty', []],
  ['the feed only contains categories and case text', [
    sampleCase,
    { ...sampleCase, topicId: '43' },
    { ...sampleCase, topicId: '44', category: '客服退款', text: '任何案例正文都不是场景名称的依据' },
  ]],
] as const)('shows only All when %s', async (_description, cases) => {
  const list = vi.spyOn(communityApi, 'list').mockResolvedValue({ items: [...cases] })
  const ranking = vi.spyOn(communityApi, 'ranking').mockResolvedValue({ items: [], asOf: '2026-01-01T00:00:00Z' })
  const router = await at('/community')
  const view = mount(CommunityView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  const filters = view.get('[aria-label="按原案例筛选"]').findAll('button')
  expect(filters.map(button => button.text())).toEqual(['全部'])
  expect(filters[0].attributes('aria-pressed')).toBe('true')
  expect(view.findAll('[data-testid="community-item"]')).toHaveLength(cases.length)
  expect(list).toHaveBeenCalledExactlyOnceWith(undefined, undefined)
  expect(ranking).toHaveBeenCalledExactlyOnceWith({ category: undefined })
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
  expect(list).toHaveBeenLastCalledWith(undefined, 'discussion-page-2')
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
  const pinia = signedIn()
  const auth = useAuthStore()
  auth.ready = true
  vi.spyOn(membershipApi, 'mine').mockImplementation(async () => ({
    userId: auth.account!.id,
    status: auth.account!.id === '7' ? 'ACTIVE' : 'SUSPENDED',
    version: '1',
  }))
  await appRouter.push('/home')
  const view = mount(AppNav, { global: { plugins: [pinia, appRouter] } })
  try {
    await flushPromises()
    expect(view.get('[data-testid="nav-community"]').attributes('href')).toBe('/community')
    expect(view.find('a[href="/me"]').exists()).toBe(true)
    await appRouter.push('/community/cases/42')
    expect(appRouter.currentRoute.value.path).toBe('/community/cases/42')
    await appRouter.push('/configuration/reverse')
    expect(appRouter.currentRoute.value.path).toBe('/configuration/reverse')
    auth.account = { id: '8', username: 'synthetic-8', role: 'USER' }
    await flushPromises()
    expect(view.find('[data-testid="nav-community"]').exists()).toBe(false)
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
