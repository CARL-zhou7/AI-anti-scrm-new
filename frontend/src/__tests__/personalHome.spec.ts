import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import App from '../App.vue'
import router from '../router'
import { useAuthStore } from '../stores/auth'
import { historyApi } from '../api/history'
import { membershipApi } from '../api/membership'
import { reportApi } from '../api/report'
import { simulationApi } from '../api/simulation'
import { ApiError, http } from '../api/http'
import type { ActivityPage } from '../api/cases'

afterEach(() => vi.restoreAllMocks())

it('opens personal records through the real router, isolates accounts and preserves legacy URLs', async () => {
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  const pinia = createPinia()
  setActivePinia(pinia)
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
  vi.spyOn(historyApi, 'list').mockImplementation(async () => ({
    items: auth.account?.id === '7' ? [item] : [], nextCursor: null, hasMore: false,
  }))
  const person = { id: '1', name: '测试画像', age: 30, gender: '男', avatar: { url: '/test.webp' } }
  vi.spyOn(historyApi, 'visit').mockImplementation(async () => {
    if (auth.account?.id !== '7') throw new ApiError(404, 'NOT_FOUND', '资源不存在或不可访问')
    return { sessionId: '11', status: 'FINISHED', startedAt: at, configuration: {
      scenario: { name: item.scenarioName, code: 'TASK_REBATE' }, scammer: person, victim: person,
    }, rounds: [], report } as unknown as Awaited<ReturnType<typeof historyApi.visit>>
  })
  vi.spyOn(reportApi, 'view').mockImplementation(async () => {
    if (auth.account?.id !== '7') throw new ApiError(404, 'NOT_FOUND', '资源不存在或不可访问')
    return { sessionId: '11', simulationStatus: 'FINISHED', report, riskSeries: [],
      unavailableReason: null, outcome: null, content: null }
  })
  vi.spyOn(simulationApi, 'state').mockRejectedValue(new ApiError(404, 'NOT_FOUND', '无快照'))
  let finishOld!: (page: ActivityPage) => void
  const oldResponse = new Promise<ActivityPage>(resolve => { finishOld = resolve })
  const activity = vi.spyOn(http, 'get')
    .mockResolvedValueOnce({ items: [{ kind: 'REPORT', targetId: '11', title: '本人旧复盘', at, contractVersion: 3 }] })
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
    expect(app.get('[data-testid=personal-home]').get('a[href*="REVERSE"]').text()).toBe('反向演练')
    await app.get('[data-testid=history-item]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/history/11')
    expect(app.get('[data-testid=history-detail]').text()).toContain('甲的旧观看记录')
    await app.get('[data-testid=history-report-link]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/simulations/11/report')
    expect(app.get('[data-testid=report-status]').text()).toBe('已完成')

    await router.push('/me?kind=REPORT')
    await flushPromises()
    expect(app.get('main a[href="/simulations/11/report"]').text()).toBe('本人旧复盘')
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
