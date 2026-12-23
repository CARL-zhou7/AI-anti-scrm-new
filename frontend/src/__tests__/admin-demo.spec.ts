import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import AdminDemoView from '../views/AdminDemoView.vue'
import { contentApi } from '../api/content'
import { communityExperienceApi } from '../api/communityExperience'
import { simulationApi } from '../api/simulation'
import { ApiError } from '../api/http'
import type { ReverseCatalog, Scenario, ScammerProfilePayload, StartRequest, VictimProfilePayload } from '../api/types'

const RouterLinkStub = defineComponent({ props: { to: [String, Object] }, template: '<a><slot /></a>' })
const push = vi.hoisted(() => vi.fn())
vi.mock('vue-router', async original => ({
  ...(await original<typeof import('vue-router')>()),
  useRouter: () => ({ push }),
}))

const scenarios: Scenario[] = [
  { id: '1', code: 'TASK_REBATE', name: '刷单返利诈骗', description: '', focus: '' },
  { id: '2', code: 'FAKE_INVESTMENT', name: '虚假投资诈骗', description: '', focus: '' },
]
const scammer: ScammerProfilePayload = {
  id: '11', avatar: { key: 's', url: '/s' }, speakingAvatar: { key: 's2', url: '/s2' }, name: '骗子甲', age: 35,
  gender: '男', identity: '身份甲', description: '描述甲', contextTime: '时间甲', contextPlace: '地点甲', currentState: '状态甲',
  fraudExperience: 'HIGH', speechSkill: 'MEDIUM', manipulationSkill: 'LOW', behaviorTraits: '行为甲',
}
const watchVictim: VictimProfilePayload = {
  id: '21', avatar: { key: 'v', url: '/v' }, speakingAvatar: { key: 'v2', url: '/v2' }, name: '受害者甲', age: 22,
  gender: '女', identity: '身份乙', description: '描述乙', contextTime: '时间乙', contextPlace: '地点乙', currentState: '状态乙',
  antiFraudAwareness: 'MEDIUM', riskTendency: 'HIGH', personalityTraits: '性格乙',
}
const reverseVictim: VictimProfilePayload = { ...watchVictim, id: '22', name: 'AI 人物乙' }
const reverseCatalog: ReverseCatalog = {
  scenarios, scammers: [scammer], victims: [reverseVictim],
}
const experiences = [
  { id: '27', topicId: '38', scenarioId: '1', title: '观看案例', introduction: '简介', modes: ['WATCH'] as ('WATCH' | 'REVERSE')[] },
  { id: '28', topicId: '39', scenarioId: '1', title: '反向案例', introduction: '简介', modes: ['REVERSE'] as ('WATCH' | 'REVERSE')[] },
  { id: '29', topicId: '40', scenarioId: '2', title: '双模式案例', introduction: '简介', modes: ['WATCH', 'REVERSE'] as ('WATCH' | 'REVERSE')[] },
  { id: 'admitted:30', topicId: '41', scenarioId: '2', title: '准入案例', introduction: '简介', modes: ['WATCH', 'REVERSE'] as ('WATCH' | 'REVERSE')[] },
]

beforeEach(() => {
  push.mockReset().mockResolvedValue(undefined)
  vi.spyOn(contentApi, 'listScenarios').mockResolvedValue(scenarios)
  vi.spyOn(contentApi, 'listScammerProfiles').mockResolvedValue({ items: [scammer], nextCursor: null, hasMore: false })
  vi.spyOn(contentApi, 'listVictimProfiles').mockResolvedValue({ items: [watchVictim], nextCursor: null, hasMore: false })
  vi.spyOn(simulationApi, 'reverseCatalog').mockResolvedValue(reverseCatalog)
  vi.spyOn(simulationApi, 'start')
  vi.spyOn(communityExperienceApi, 'list').mockResolvedValue(experiences)
})
afterEach(() => { vi.restoreAllMocks() })

function optionValues(wrapper: ReturnType<typeof mount>) {
  return wrapper.findAll('[data-testid=admin-demo-scenario] option').map(option => option.attributes('value'))
}

it('applies the scene search only when the search button is clicked', async () => {
  const wrapper = mount(AdminDemoView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  const all = optionValues(wrapper)
  const search = wrapper.get('#admin-demo-search')
  const button = wrapper.get('.demo-search button')
  await search.setValue(' 准入 ')
  expect(optionValues(wrapper)).toEqual(all)
  await button.trigger('click')
  expect(optionValues(wrapper)).toEqual(['community:admitted:30'])
  await search.setValue('')
  expect(optionValues(wrapper)).toEqual(['community:admitted:30'])
  await button.trigger('click')
  expect(optionValues(wrapper)).toEqual(all)
  expect(push).not.toHaveBeenCalled()
  expect(simulationApi.start).not.toHaveBeenCalled()
  wrapper.unmount()
})

it('lists approved community cases by mode and enters watch demonstration with the case id', async () => {
  const wrapper = mount(AdminDemoView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()

  expect(optionValues(wrapper)).toEqual(['1', '2', 'community:27', 'community:29', 'community:admitted:30'])
  expect(wrapper.findAll('optgroup').map(group => group.attributes('label'))).toContain('社区评议通过案例')
  expect(wrapper.get('optgroup[label="志愿者社区准入案例"]').text()).toContain('准入案例')
  await wrapper.get('[data-testid=admin-demo-scenario]').setValue('community:27')
  await wrapper.get('form').trigger('submit')
  expect(simulationApi.start).not.toHaveBeenCalled()
  expect(push).toHaveBeenCalledWith({ path: '/admin/demo/run', query: {
    scenarioId: '1', scammerProfileId: '11', victimProfileId: '21', communityExperienceId: '27',
  } })
  wrapper.unmount()
})

it('switches to reverse demonstration, lists only reverse-compatible cases and starts with the admin contract', async () => {
  vi.mocked(simulationApi.start).mockResolvedValue({ sessionId: '900' } as never)
  const wrapper = mount(AdminDemoView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()

  await wrapper.get('[data-testid=admin-demo-mode-reverse]').trigger('click')
  expect(optionValues(wrapper)).toEqual(['1', '2', 'community:28', 'community:29', 'community:admitted:30'])
  expect(wrapper.find('[data-testid=admin-demo-scammer]').exists()).toBe(false)
  expect(wrapper.get('[data-testid=admin-demo-victim]').text()).toContain('AI 人物乙')

  await wrapper.get('[data-testid=admin-demo-scenario]').setValue('community:28')
  await wrapper.get('[data-testid=admin-demo-stage-role]').setValue('虚构客服')
  await wrapper.get('form').trigger('submit')
  await flushPromises()

  const request = vi.mocked(simulationApi.start).mock.calls[0]![0] as StartRequest
  expect(request).toEqual(expect.objectContaining({
    mode: 'REVERSE', scenarioId: '1', scammerProfileId: '11', victimProfileId: '22',
    stageRole: '虚构客服', communityExperienceId: '28',
  }))
  expect(request.startRequestId).toMatch(/^[0-9a-f-]{36}$/)
  expect(push).toHaveBeenCalledWith({ path: '/admin/demo/run', query: { reverseSession: '900' } })
  wrapper.unmount()
})

it('requires a stage role for reverse demonstration and offers to continue an active reverse run', async () => {
  vi.mocked(simulationApi.start).mockRejectedValueOnce(
    new ApiError(409, 'ACTIVE_SIMULATION_EXISTS', '已有进行中的演绎', [], null, '901'))
  vi.spyOn(simulationApi, 'state').mockResolvedValue({ sessionId: '901', reverse: true, status: 'RUNNING' } as never)
  const wrapper = mount(AdminDemoView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  await wrapper.get('[data-testid=admin-demo-mode-reverse]').trigger('click')
  await wrapper.get('form').trigger('submit')
  expect(wrapper.get('[data-testid=admin-demo-error]').text()).toBe('请填写舞台角色并选择 AI 人物')
  expect(simulationApi.start).not.toHaveBeenCalled()

  await wrapper.get('[data-testid=admin-demo-stage-role]').setValue('虚构客服')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(simulationApi.state).toHaveBeenCalledWith('901')
  expect(wrapper.findComponent(RouterLinkStub).props('to')).toEqual({ path: '/admin/demo/run', query: { reverseSession: '901' } })
  wrapper.unmount()
})
