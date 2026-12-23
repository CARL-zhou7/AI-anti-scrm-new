import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import App from '../App.vue'
import router from '../router'
import { useAuthStore } from '../stores/auth'
import { useChatConnection } from '../stores/chatConnection'
import { chatApi } from '../api/chat'
import { historyApi } from '../api/history'
import { membershipApi } from '../api/membership'
import { personalHomeApi } from '../api/personalHome'
import { reportApi } from '../api/report'
import { simulationApi } from '../api/simulation'
import { ApiError, http } from '../api/http'
import type { ActivityPage } from '../api/cases'
import PersonalHomeView from '../views/PersonalHomeView.vue'

afterEach(() => vi.restoreAllMocks())

it('shows the case label on proposals, branches, and votes', async () => {
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.account = { id: '7', username: '测试甲', role: 'USER' }
  auth.ready = true
  vi.spyOn(membershipApi, 'mine').mockResolvedValue({ userId: '7', status: 'ACTIVE', version: '1' })
  const item = { at: '2026-12-13T00:00:00Z', contractVersion: 4, caseCategory: 'TASK_REBATE' }
  vi.spyOn(personalHomeApi, 'activity').mockImplementation(async kind => {
    if (kind === 'CONTRIBUTION') return { items: [
      { ...item, kind, targetId: '12', topicId: '42', title: '提议 #12', caseTitle: '虚假返利任务要求垫付' },
    ] }
    if (kind === 'REVIEW') return { items: [
      { ...item, kind, targetId: '2', topicId: '42', title: '评议 #2 · 赞成', caseTitle: '虚假返利任务要求垫付' },
      { ...item, kind, targetId: '3', topicId: '43', title: '评议 #3 · 反对' },
    ] }
    return { items: [{ ...item, kind, targetId: '51', topicId: '43', title: '主分支' }] }
  })
  await router.push('/me?kind=CONTRIBUTION')
  const view = mount(PersonalHomeView, { global: { plugins: [pinia, router] } })
  try {
    await flushPromises()
    expect(view.get('.personal-activity li').text()).toContain('所属案例：虚假返利任务要求垫付 · 案例 #42')
    expect(view.get('.personal-activity a').attributes('href')).toBe('/community/cases/42?proposal=12')
    await router.push('/me?kind=BRANCH')
    await flushPromises()
    expect(view.get('.personal-activity li').text()).toContain('所属案例：刷单返利诈骗 · 案例 #43')
    expect(view.get('.personal-activity a').attributes('href')).toBe('/community/cases/43?branch=51')
    await router.push('/me?kind=REVIEW')
    await flushPromises()
    const [namedVote, unnamedVote] = view.findAll('.personal-activity li')
    expect(namedVote.text()).toContain('评议 #2 · 赞成')
    expect(namedVote.text()).toContain('所属案例：虚假返利任务要求垫付 · 案例 #42')
    expect(namedVote.get('a').attributes('href')).toBe('/community/cases/42?review=2')
    expect(unnamedVote.text()).toContain('所属案例：刷单返利诈骗 · 案例 #43')
  } finally {
    view.unmount()
  }
})

it('opens personal records through the real router, isolates accounts and preserves legacy URLs', async () => {
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  vi.spyOn(chatApi, 'processing').mockResolvedValue({ rtcEnabled: false, analysis: false, transcription: false,
    analysisProvider: '', transcriptionProvider: '' })
  const pinia = createPinia()
  setActivePinia(pinia)
  vi.spyOn(useChatConnection(), 'start').mockImplementation(() => {})
  const auth = useAuthStore()
  auth.account = { id: '7', username: '测试甲', role: 'USER' }
  auth.ready = true
  vi.spyOn(membershipApi, 'mine').mockImplementation(async () => ({
    userId: auth.account!.id, status: 'NONE', version: '0',
  }))
  const at = '2026-10-19T08:00:00Z'
  const report = { status: 'SUCCEEDED', displayText: '已完成', canRetry: false, attemptNo: 1, updatedAt: at, error: null } as const
  const item = { sessionId: '11', startedAt: at, scenarioName: '甲的旧观看记录', scammerName: '甲', victimName: '乙',
    status: 'FINISHED', report, outcome: null, interruption: null } as const
  const noReport = { ...item, sessionId: '12', scenarioName: '无报告的观看记录', status: 'INTERRUPTED', report: null } as const
  const list = vi.spyOn(historyApi, 'list').mockImplementation(async params => {
    if (auth.account?.id !== '7') return { items: [], nextCursor: null, hasMore: false }
    return params?.cursor === 'next'
      ? { items: [noReport, { ...item, sessionId: '10' }], nextCursor: null, hasMore: false }
      : { items: [item, noReport], nextCursor: 'next', hasMore: true }
  })
  const person = { id: '1', name: '测试画像', age: 30, gender: '男', avatar: { url: '/test.webp' } }
  const detail = vi.spyOn(historyApi, 'detail').mockImplementation(async () => {
    if (auth.account?.id !== '7') throw new ApiError(404, 'NOT_FOUND', '资源不存在或不可访问')
    return { sessionId: '11', status: 'FINISHED', startedAt: at, configuration: {
      scenario: { name: item.scenarioName, code: 'TASK_REBATE' }, scammer: person, victim: person,
    }, rounds: [], report } as unknown as Awaited<ReturnType<typeof historyApi.visit>>
  })
  const visit = vi.spyOn(historyApi, 'visit').mockImplementation(detail)
  vi.spyOn(reportApi, 'view').mockImplementation(async () => {
    if (auth.account?.id !== '7') throw new ApiError(404, 'NOT_FOUND', '资源不存在或不可访问')
    return { sessionId: '11', simulationStatus: 'FINISHED', report, riskSeries: [],
      unavailableReason: null, outcome: null, content: null }
  })
  vi.spyOn(simulationApi, 'state').mockRejectedValue(new ApiError(404, 'NOT_FOUND', '无快照'))
  let finishOld!: (page: ActivityPage) => void
  const oldResponse = new Promise<ActivityPage>(resolve => { finishOld = resolve })
  const activity = vi.spyOn(http, 'get')
    .mockImplementationOnce(() => oldResponse)
    .mockResolvedValue({ items: [] })

  await router.push('/history')
  const app = mount(App, { global: { plugins: [pinia, router] } })
  try {
    await flushPromises()
    expect(app.get('[data-testid=history-item]').attributes('href')).toBe('/history/11')
    await app.get('nav[aria-label="主导航"] a[href="/me"]').trigger('click')
    await flushPromises()
    expect(app.get('[data-testid=personal-home]').text()).toContain('甲的旧观看记录')
    expect(app.get('[aria-label="个人记录分类"] a[aria-current=page]').text()).toBe('演绎记录')
    expect(app.find('a[href*="kind=REPORT"]').exists()).toBe(false)
    expect(app.get('[data-testid=personal-home]').get('a[href*="REVERSE"]').text()).toBe('反向演练')
    const historyRows = () => app.findAll('[data-testid=history-item]')
    expect(historyRows()).toHaveLength(2)
    expect(historyRows()[1]!.text()).toContain('无报告的观看记录')
    expect(historyRows()[1]!.find('a[href$="/report"]').exists()).toBe(false)
    expect(historyRows()[0]!.get('a[href$="/report"]').text()).toBe('查看复盘')
    await app.get('[data-testid=history-more]').trigger('click')
    await flushPromises()
    expect(list).toHaveBeenLastCalledWith({ cursor: 'next' })
    expect(historyRows()).toHaveLength(3)
    expect(historyRows()[2]!.get('a[href="/simulations/10/report"]').text()).toBe('查看复盘')
    expect(activity).not.toHaveBeenCalled()
    expect(visit).not.toHaveBeenCalled()

    await app.get('main a[href="/history/11"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/history/11')
    expect(app.get('[data-testid=history-detail]').text()).toContain('甲的旧观看记录')
    expect(visit).toHaveBeenCalledTimes(1)
    auth.account = { id: '8', username: '测试乙', role: 'USER' }
    await flushPromises()
    expect(app.get('[data-testid=history-detail-error]').text()).toContain('不可访问')
    expect(visit).toHaveBeenCalledTimes(1)
    auth.account = { id: '7', username: '测试甲', role: 'USER' }
    await flushPromises()
    expect(visit).toHaveBeenCalledTimes(1)
    await app.get('[data-testid=history-report-link]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/simulations/11/report')
    expect(app.get('[data-testid=report-status]').text()).toBe('已完成')

    await router.push('/me?kind=REPORT')
    await flushPromises()
    expect(app.get('main a[href="/simulations/11/report"]').text()).toBe('查看复盘')
    expect(activity).not.toHaveBeenCalled()
    await app.get('main a[href="/history/11"]').trigger('click')
    await flushPromises()
    expect(visit).toHaveBeenCalledTimes(2)
    await router.push('/me?kind=FOOTPRINT')
    await flushPromises()
    expect(activity).toHaveBeenLastCalledWith('/me/activity?kind=FOOTPRINT')
    auth.account = { id: '8', username: '测试乙', role: 'USER' }
    await flushPromises()
    finishOld({ items: [{ kind: 'FOOTPRINT', targetId: '11', title: '甲的迟到足迹', at, contractVersion: 3 }] })
    await flushPromises()
    expect(app.get('[data-testid=personal-home]').text()).toContain('测试乙')
    expect(app.get('[data-testid=activity-empty]').text()).toBe('暂无足迹')
    expect(app.text()).not.toContain('甲的迟到足迹')
    await router.push('/history')
    await flushPromises()
    expect(app.get('[data-testid=history-empty]').text()).toContain('本人暂无记录')
    await router.push('/history/11')
    await flushPromises()
    expect(app.get('[data-testid=history-detail-error]').text()).toContain('不可访问')
    await router.push('/simulations/11/report')
    await flushPromises()
    expect(app.get('[data-testid=report-load-error]').text()).toContain('不可访问')
  } finally {
    app.unmount()
  }
})

it('records a new video opening but rechecks access without recording on account change', async () => {
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.account = { id: '7', username: '测试甲', role: 'USER' }
  auth.ready = true
  vi.spyOn(membershipApi, 'mine').mockImplementation(async () => ({
    userId: auth.account!.id, status: 'NONE', version: '0',
  }))
  const shared = { label: '已打开的共享视频', aiSimulated: true, mediaUrl: '/example.mp4', shareId: '6', videoId: '8' }
  vi.spyOn(personalHomeApi, 'activity').mockResolvedValue({ items: [{
    kind: 'FOOTPRINT', targetId: '8', title: shared.label, at: '2026-12-13T00:00:00Z', contractVersion: 4,
  }] })
  const visitVideo = vi.spyOn(personalHomeApi, 'visitVideo').mockResolvedValue({ shared, favorite: true })
  const viewVideo = vi.spyOn(personalHomeApi, 'viewVideo').mockRejectedValue(new ApiError(404, 'NOT_FOUND', '视频不可访问'))
  const visitShare = vi.spyOn(personalHomeApi, 'visitShare').mockResolvedValue({ shared, favorite: true })
  const viewShare = vi.spyOn(personalHomeApi, 'viewShare').mockRejectedValue(new ApiError(404, 'NOT_FOUND', '链接已撤回'))
  await router.push('/me?kind=FOOTPRINT')
  const app = mount(App, { global: { plugins: [pinia, router] } })
  try {
    await flushPromises()
    expect(app.text()).toContain('最近 72 小时')
    expect(visitVideo).not.toHaveBeenCalled()
    await app.get('main a[href="/me/videos/8"]').trigger('click')
    await flushPromises()
    expect(visitVideo).toHaveBeenCalledExactlyOnceWith('8')
    expect(app.text()).toContain(shared.label)
    auth.account = { id: '9', username: '测试乙', role: 'USER' }
    await flushPromises()
    expect(viewVideo).toHaveBeenCalledExactlyOnceWith('8')
    expect(visitVideo).toHaveBeenCalledTimes(1)
    expect(app.text()).not.toContain(shared.label)

    await router.push('/share/test-token')
    await flushPromises()
    expect(visitShare).toHaveBeenCalledExactlyOnceWith('test-token')
    expect(app.find('[data-testid=share-player]').exists()).toBe(true)
    auth.account = { id: '7', username: '测试甲', role: 'USER' }
    await flushPromises()
    expect(viewShare).toHaveBeenCalledExactlyOnceWith('test-token')
    expect(visitShare).toHaveBeenCalledTimes(1)
    expect(app.get('[data-testid=share-error]').text()).toContain('已撤回')
  } finally {
    app.unmount()
  }
})

it('links reverse records to their mode-specific routes and reserves video for WATCH', async () => {
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.account = { id: '7', username: '测试甲', role: 'USER' }
  auth.ready = true
  vi.spyOn(membershipApi, 'mine').mockResolvedValue({ userId: '7', status: 'NONE', version: '0' })
  const reverseActivity = { kind: 'REVERSE', mode: 'REVERSE', at: '2026-10-19T08:00:00Z', contractVersion: 4 } as const
  const activity = vi.spyOn(personalHomeApi, 'activity').mockImplementation(async () => ({
    items: auth.account?.id === '7' ? [
      { ...reverseActivity, targetId: '21', title: '进行中的反向演练', status: 'RUNNING' },
      { ...reverseActivity, targetId: '22', title: '无报告的反向演练', status: 'INTERRUPTED' },
    ] : [],
  }))
  vi.spyOn(simulationApi, 'state').mockRejectedValue(new ApiError(404, 'NOT_FOUND', '无快照'))
  const report = vi.spyOn(reportApi, 'view').mockImplementation(async id => id === '22' ? {
    sessionId: id, simulationStatus: 'INTERRUPTED', mode: 'REVERSE', unavailableReason: 'NO_DIALOGUE',
    report: null, riskSeries: [], outcome: null, content: null,
  } : {
    sessionId: id, simulationStatus: 'FINISHED', unavailableReason: null,
    report: null, riskSeries: [], outcome: null, content: null,
  })

  await router.push('/me?kind=REVERSE')
  const app = mount(App, { global: { plugins: [pinia, router] } })
  try {
    await flushPromises()
    expect(activity).toHaveBeenCalledExactlyOnceWith('REVERSE', undefined)
    expect(app.get('main a[href="/simulation?reverseSession=21"]').text()).toBe('进行中的反向演练')
    expect(app.findAll('main button').filter(button => button.text() === '删除会话')).toHaveLength(1)
    await app.get('main a[href="/simulations/22/report"]').trigger('click')
    await flushPromises()
    expect(report).toHaveBeenCalledWith('22')
    expect(app.get('[data-testid=report-interrupted]').text()).toContain('尚无完整对话')
    expect(app.find('[data-testid=video-generate]').exists()).toBe(false)

    await router.push('/simulations/11/report')
    await flushPromises()
    expect(app.find('[data-testid=video-generate]').exists()).toBe(true)
    await router.push('/me?kind=REVERSE')
    await flushPromises()
    auth.account = { id: '8', username: '测试乙', role: 'USER' }
    await flushPromises()
    expect(app.get('[data-testid=activity-empty]').text()).toBe('暂无反向演练记录')
    expect(app.find('main a[href="/simulations/22/report"]').exists()).toBe(false)
    const start = app.get('[data-testid=reverse-start]')
    expect(start.text()).toBe('开始体验')
    expect(start.attributes('href')).toBe('/configuration')
  } finally {
    app.unmount()
  }
})
