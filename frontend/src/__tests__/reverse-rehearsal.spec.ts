import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { RouterView } from 'vue-router'
import router from '../router'
import { useAuthStore } from '../stores/auth'
import { ApiError } from '../api/http'
import { simulationApi } from '../api/simulation'
import { communityExperienceApi } from '../api/communityExperience'
import { reportApi } from '../api/report'
import type { Configuration, LiveMessage, ReportView, SimulationState } from '../api/types'
import * as audioTracks from '../simulation/audioTrack'
import ReverseTurnPanel from '../components/simulation/ReverseTurnPanel.vue'
import VoiceRecorder from '../components/VoiceRecorder.vue'

const common = { id: '1', age: 31, gender: '女', identity: '虚构人物', description: '可以核实或拒绝',
  contextTime: '', contextPlace: '', currentState: '',
  avatar: { key: 'fixture', url: '/fixture.png' }, speakingAvatar: { key: 'fixture', url: '/fixture.png' } }
const configuration: Configuration = {
  scenario: { id: '1', code: 'TASK_REBATE', name: '任务返利', description: '虚构情景', focus: '' },
  scammer: { ...common, name: '联络人', fraudExperience: 'LOW', speechSkill: 'LOW', manipulationSkill: 'LOW', behaviorTraits: '' },
  victim: { ...common, name: '来访者', identity: '小型商店经营者', familyStatus: '与家人共同生活',
    currentState: '正在整理账目', antiFraudAwareness: 'HIGH', riskTendency: 'LOW', personalityTraits: '习惯记账',
    incomeDescription: '每月家庭支持 2000 元', monthlyExpenseYuan: 2500, initialSavingsYuan: 12000,
    availableFundsYuan: 3000, reservedFundsYuan: 9000, generalReserveFundsYuan: 7500,
    emergencyReserveFundsYuan: 1500, reservedFundsNote: '保留生活费和应急开支',
    profileSchemaVersion: 3, scenarioProfiles: [{
      scenarioCode: 'TASK_REBATE', needs: '了解具体工作内容', relevantExperience: '有兼职经验',
      judgmentBasis: '查看公开说明', verificationHabits: '通过官方渠道核实', actionBoundaries: '保留独立判断',
      stopConditions: '发现信息不一致', recentEvents: '刚整理完账目', consultationsTransactions: '无',
      sharedExperiences: '无', contactBackground: '收到新的联系', initialTrustMode: '从已知信息开始判断',
    }] },
}
const funds = { fundsRecorded: false, initialAvailableYuan: null, availableBalanceYuan: null, totalPaidYuan: null,
  totalRefundedYuan: null, actualLossYuan: null, additionalPaymentCount: null, reserveReleasedYuan: null, flows: null }

function state(roundNo: number): SimulationState {
  return { sessionId: '9', status: 'RUNNING', stateVersion: '3', startedAt: '', deadlineAt: null, endedAt: null,
    currentRoundNo: roundNo, configuration, latestRiskScore: null, outcome: null, interruption: null,
    readingUntil: null, nextAction: null, paused: false, pausedAt: null, pausedCreditMs: 0, report: null, funds,
    reverse: { hintDelayMs: roundNo === 1 ? 0 : null },
    currentRound: { roundNo, phase: 'WAITING_USER_INPUT', interactionComplete: false, presentationComplete: false,
      messages: [], analysis: null, readingUntil: null } }
}

beforeEach(() => {
  sessionStorage.clear()
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.account = { id: '7', username: '测试', role: 'USER' }
  vi.spyOn(auth, 'bootstrap').mockResolvedValue()
  vi.spyOn(communityExperienceApi, 'list').mockResolvedValue([])
})
afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  sessionStorage.clear()
})

it('opens the original WATCH configuration from the start experience cards', async () => {
  await router.push('/configuration')
  const start = mount(RouterView, { global: { plugins: [router] } })
  expect(start.get('h1').text()).toBe('经典案例和玩法')
  expect(start.get('#community-experience-title').text()).toBe('真实案例体验')
  expect(start.get('[data-testid="experience-watch"]').attributes('href')).toBe('/configuration/watch')
  expect(start.get('[data-testid="experience-reverse"]').attributes('href')).toBe('/configuration/reverse')
  expect(router.resolve('/configuration/watch').matched[0]?.components?.default).toHaveProperty('__name', 'ConfigurationView')
  start.unmount()
})

it('starts REVERSE from a community case when randomUUID is unavailable', async () => {
  vi.stubGlobal('crypto', { getRandomValues: (bytes: Uint8Array) => bytes.fill(0xff) })
  const experience = { id: '27', topicId: '38', scenarioId: '1', title: '兼职群里的回报承诺',
    introduction: '当事人收到了一条兼职邀请。', modes: ['WATCH', 'REVERSE'] as const }
  const result = { ...experience, modes: [...experience.modes] }
  vi.mocked(communityExperienceApi.list).mockResolvedValue([result])
  vi.spyOn(communityExperienceApi, 'get').mockResolvedValue(result)
  vi.spyOn(simulationApi, 'reverseCatalog').mockResolvedValue({
    scenarios: [configuration.scenario], scammers: [configuration.scammer], victims: [configuration.victim],
  })
  const begin = vi.spyOn(simulationApi, 'start').mockResolvedValue(state(1))
  vi.spyOn(simulationApi, 'state').mockResolvedValue(state(1))
  vi.spyOn(simulationApi, 'reverseHint').mockResolvedValue({ text: '先核实情景中的信息。' })
  const dialog = HTMLDialogElement.prototype
  Object.defineProperty(dialog, 'showModal', { configurable: true, value(this: HTMLDialogElement) { this.open = true } })
  Object.defineProperty(dialog, 'close', { configurable: true, value(this: HTMLDialogElement) { this.open = false } })
  await router.push('/configuration')
  const view = mount(RouterView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="experience-watch"]').attributes('href')).toBe('/configuration/watch')
  expect(view.get('[data-testid="experience-reverse"]').attributes('href')).toBe('/configuration/reverse')
  const card = view.get('.experience-case')
  expect(card.text()).toContain(experience.title)
  expect(card.get('a').attributes('href')).toBe('/configuration/watch?communityExperienceId=27')
  await card.get('a[href*="reverse?"]').trigger('click')
  await flushPromises()
  await view.get('dialog .button-primary').trigger('click')
  await flushPromises()
  expect(view.find('[data-testid="reverse-scenes"]').exists()).toBe(false)
  const profiles = view.get('[data-testid="reverse-portraits"]')
  expect(profiles.text()).toContain(experience.title)
  await profiles.get('input').setValue('虚构联络员')
  await profiles.get('select').setValue('1')
  await profiles.trigger('submit')
  await flushPromises()
  expect(begin).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({
    mode: 'REVERSE', scenarioId: '1', communityExperienceId: '27',
    startRequestId: 'ffffffff-ffff-4fff-bfff-ffffffffffff',
  }))
  view.unmount()
})

it.each(['confirm', 'close'])('dismisses instructions via %s, then confirms scene and profiles into the shared stage', async dismiss => {
  const catalog = vi.spyOn(simulationApi, 'reverseCatalog').mockResolvedValue({
    scenarios: [configuration.scenario], scammers: [configuration.scammer], victims: [configuration.victim],
  })
  const started = state(1)
  started.configuration = { ...configuration, scammer: { ...configuration.scammer, name: '虚构联络员小许' } }
  const begin = vi.spyOn(simulationApi, 'start').mockResolvedValue(started)
  vi.spyOn(simulationApi, 'state').mockResolvedValue(started)
  vi.spyOn(simulationApi, 'reverseHint').mockResolvedValue({ text: '只观察已经确认的事实。' })
  const exit = vi.spyOn(simulationApi, 'exitKeepalive')
  const dialog = HTMLDialogElement.prototype
  Object.defineProperty(dialog, 'showModal', { configurable: true, value(this: HTMLDialogElement) { this.open = true } })
  Object.defineProperty(dialog, 'close', { configurable: true, value(this: HTMLDialogElement) { this.open = false } })
  await router.push('/configuration/reverse')
  const view = mount(RouterView, { global: { plugins: [router] } })
  expect(view.get('dialog').attributes('open')).toBeDefined()
  expect(catalog).not.toHaveBeenCalled()
  expect(view.find('[data-testid="reverse-scenes"]').exists()).toBe(false)
  await view.get(dismiss === 'close' ? '[aria-label="关闭说明"]' : 'dialog .button-primary').trigger('click')
  await flushPromises()
  const scenes = view.get('[data-testid="reverse-scenes"]')
  await scenes.get('.options button').trigger('click')
  await scenes.get('.button-primary').trigger('click')
  expect(begin).not.toHaveBeenCalled()
  const portraits = view.get('[data-testid="reverse-portraits"]')
  await portraits.get('select').setValue('1')
  expect(portraits.get('button[type="submit"]').attributes('disabled')).toBeDefined()
  await portraits.get('input').setValue('  虚构联络员小许  ')
  expect(portraits.get('.portrait').text()).toContain('来访者')
  for (const detail of ['小型商店经营者', '与家人共同生活', '正在整理账目', '通过官方渠道核实']) {
    expect(portraits.get('.portrait').text()).toContain(detail)
  }
  const beforeStart = portraits.get('[data-testid="profile-financials"]').text()
  for (const value of ['12,000 元', '3,000 元', '9,000 元', '2,500 元']) expect(beforeStart).toContain(value)
  await portraits.trigger('submit')
  await flushPromises()
  expect(begin).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({
    mode: 'REVERSE', scenarioId: '1', stageRole: '虚构联络员小许', victimProfileId: '1',
  }))
  expect(router.currentRoute.value.query.reverseSession).toBe('9')
  expect(view.get('[data-testid="stage-character-left"] img').attributes('alt')).toBe('虚构联络员小许')
  expect(view.get('[data-testid="stage-character-right"] img').attributes('alt')).toBe('来访者')
  expect(view.get('[data-testid="reverse-portrait"]').text()).toContain('通过官方渠道核实')
  expect(view.get('[data-testid="profile-financials"]').text()).toBe(beforeStart)
  expect(view.find('[data-testid="magic-orb-toggle"]').exists()).toBe(false)
  expect(view.get('textarea').element.value).toBe('')
  window.dispatchEvent(new Event('pagehide'))
  expect(exit).not.toHaveBeenCalled()
  view.unmount()
})

function turn(roundNo: number, hintDelayMs: number | null) {
  return mount(ReverseTurnPanel, { props: { accountId: '7', sessionId: '9', roundNo,
    version: '3', active: true, hintDelayMs, victim: configuration.victim, scenarioCode: configuration.scenario.code } })
}

it('shows the round-one observation immediately without entering or submitting text', async () => {
  vi.useFakeTimers()
  vi.spyOn(simulationApi, 'reverseHint').mockResolvedValue({ text: '留意已知事实。' })
  const submit = vi.spyOn(simulationApi, 'submitReverse')
  const view = turn(1, 0)
  await vi.advanceTimersByTimeAsync(1)
  const hint = view.get('[data-testid="reverse-hint"]')
  expect(hint.get('strong').text()).toBe('开场提示')
  expect(hint.get('span').text()).toBe('留意已知事实。')
  expect(view.get('textarea').attributes('aria-describedby')).toBe('reverse-hint')
  expect(hint.element.nextElementSibling).toBe(view.get('form').element)
  expect(view.get('textarea').element.value).toBe('')
  expect(submit).not.toHaveBeenCalled()
  view.unmount()
})

it('uses a private voice draft and only submits the text the trainee reviews', async () => {
  const typing = vi.spyOn(simulationApi, 'reverseTyping').mockResolvedValue()
  const submit = vi.spyOn(simulationApi, 'submitReverse').mockResolvedValue({ inputId: '31', roundNo: 2 })
  const view = turn(2, null)
  const recorder = view.getComponent(VoiceRecorder)
  expect(recorder.props('purpose')).toBe('REVERSE')
  await view.get('textarea').setValue('已有的草稿。')
  recorder.vm.$emit('activity', true)
  recorder.vm.$emit('recording')
  await flushPromises()
  expect(view.get('button[type="submit"]').attributes('disabled')).toBeDefined()
  await view.get('form').trigger('submit')
  expect(submit).not.toHaveBeenCalled()

  recorder.vm.$emit('activity', false)
  recorder.vm.$emit('transcribed', '语音识别\n出的文字。')
  await flushPromises()
  expect(view.get('textarea').element.value).toBe('已有的草稿。 语音识别 出的文字。')
  expect(typing).toHaveBeenCalledExactlyOnceWith('9', 2)
  expect(submit).not.toHaveBeenCalled()

  await view.get('textarea').setValue('字'.repeat(121))
  expect(view.get('[role="alert"]').text()).toContain('最多 120 字')
  expect(view.get('button[type="submit"]').attributes('disabled')).toBeDefined()
  await view.get('textarea').setValue('已核对的台词。')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(submit).toHaveBeenCalledExactlyOnceWith('9', expect.objectContaining({
    inputType: 'TEXT', roundNo: 2, text: '已核对的台词。',
  }))
  view.unmount()
})

it('previews scene actions and submits the chosen action with the reviewed line', async () => {
  const submit = vi.spyOn(simulationApi, 'submitReverse').mockResolvedValue({ inputId: '31', roundNo: 1 })
  const view = turn(1, null)
  const actions = view.get('#reverse-action')
  expect(actions.text()).toContain('开通场内体验页')
  expect(actions.text()).not.toContain('展示演练收益')
  await actions.setValue('SHARE_SAMPLE')
  expect(view.get('[data-testid="reverse-action-preview"]').text()).toContain('动作说明')
  await view.get('#reverse-action-description').setValue('虚构的活动规则说明，列出开始和结束时间。')
  await view.get('#reverse-line').setValue('这是这次练习的说明。')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(submit).toHaveBeenCalledExactlyOnceWith('9', expect.objectContaining({
    inputType: 'ACTION', actionKind: 'SHARE_SAMPLE', text: '这是这次练习的说明。',
    actionDescription: '虚构的活动规则说明，列出开始和结束时间。',
  }))

  await view.setProps({ roundNo: 2, demo: { opened: true, points: 20 } })
  expect(view.get('[data-testid="reverse-demo"]').text()).toContain('20 演练积分')
  expect(view.get('#reverse-action').text()).toContain('展示演练收益')
  expect(view.get('#reverse-action').text()).not.toContain('开通场内体验页')
  view.unmount()
})

it.each([
  ['SHARE_FEEDBACK', '虚构群聊中有人询问如何核对来源。'],
  ['SHARE_PLATFORM', '演练站点 portal.example，用于显示本场说明。'],
  ['CUSTOM', '将通知和公开说明放在一起供对方比较。'],
])('submits the edited scene description for %s', async (actionKind, actionDescription) => {
  const submit = vi.spyOn(simulationApi, 'submitReverse').mockResolvedValue({ inputId: '31', roundNo: 1 })
  const view = turn(1, null)
  await view.get('#reverse-action').setValue(actionKind)
  await view.get('#reverse-line').setValue('请看看这里的说明。')
  expect(view.get('button[type="submit"]').attributes('disabled')).toBeDefined()
  await view.get('#reverse-action-description').setValue(actionDescription)
  await view.get('form').trigger('submit')
  expect(submit).toHaveBeenCalledExactlyOnceWith('9', expect.objectContaining({
    inputType: 'ACTION', actionKind, actionDescription,
  }))
  view.unmount()
})

it('uses a fresh request key when the player edits the action after a lost response', async () => {
  const submit = vi.spyOn(simulationApi, 'submitReverse')
    .mockRejectedValueOnce(new ApiError(0, 'NETWORK_ERROR', '暂时离线'))
    .mockResolvedValueOnce({ inputId: '31', roundNo: 1 })
  const view = turn(1, null)
  await view.get('#reverse-action').setValue('CUSTOM')
  await view.get('#reverse-line').setValue('请核对一下。')
  await view.get('#reverse-action-description').setValue('展示第一份说明。')
  await view.get('form').trigger('submit')
  await flushPromises()
  await view.get('#reverse-action-description').setValue('展示修订后的说明。')
  await view.get('form').trigger('submit')
  expect(submit).toHaveBeenCalledTimes(2)
  expect(submit.mock.calls[0][1].requestKey).not.toBe(submit.mock.calls[1][1].requestKey)
  expect(submit.mock.calls[1][1].actionDescription).toBe('展示修订后的说明。')
  view.unmount()
})

it('identifies an unsupported action response and keeps the player’s draft', async () => {
  const submit = vi.spyOn(simulationApi, 'submitReverse').mockRejectedValueOnce(
    new ApiError(400, 'VALIDATION_FAILED', '请检查输入信息', [
      { field: 'actionKind', code: 'VALUE_INVALID', message: '请选择可用的演练动作' },
    ]))
  const view = turn(1, null)
  await view.get('#reverse-line').setValue('这是我们自己做的一个公益平台，您先看看有兴趣了解吗')
  await view.get('#reverse-action').setValue('CUSTOM')
  await view.get('#reverse-action-description').setValue('给他看看我们自己搞得一个平台')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(submit).toHaveBeenCalledExactlyOnceWith('9', expect.objectContaining({
    actionKind: 'CUSTOM', actionDescription: '给他看看我们自己搞得一个平台',
  }))
  expect(view.get('[role="alert"]').text()).toContain('当前后端无法识别所选动作')
  expect(view.get<HTMLTextAreaElement>('#reverse-line').element.value).toContain('公益平台')
  expect(view.get<HTMLTextAreaElement>('#reverse-action-description').element.value).toBe('给他看看我们自己搞得一个平台')
  view.unmount()
})

it('waits 20 seconds in round two, suppresses round three after typing and deleting, and skips round four', async () => {
  vi.useFakeTimers()
  const claim = vi.spyOn(simulationApi, 'reverseHint').mockResolvedValue({ text: '核对已经确认的事实。' })
  const typing = vi.spyOn(simulationApi, 'reverseTyping').mockResolvedValue()
  const view = turn(2, 20_000)
  await vi.advanceTimersByTimeAsync(19_999)
  expect(claim).not.toHaveBeenCalled()
  await vi.advanceTimersByTimeAsync(1)
  expect(claim.mock.calls).toEqual([['9', 2], ['9', 2, true]])
  await view.setProps({ roundNo: 3, hintDelayMs: 20_000 })
  await view.get('textarea').setValue('虚构文字')
  await view.get('textarea').setValue('')
  await vi.advanceTimersByTimeAsync(21_000)
  expect(typing).toHaveBeenCalledExactlyOnceWith('9', 3)
  expect(claim).toHaveBeenCalledTimes(2)
  await view.setProps({ roundNo: 4, hintDelayMs: 0 })
  await vi.advanceTimersByTimeAsync(21_000)
  expect(claim).toHaveBeenCalledTimes(2)
  view.unmount()
})

it('retries the same hint after a lost response and only confirms it after display', async () => {
  vi.useFakeTimers()
  const view = turn(1, 0)
  const hint = vi.spyOn(simulationApi, 'reverseHint')
    .mockRejectedValueOnce(new ApiError(0, 'NETWORK_ERROR', '暂时离线'))
    .mockResolvedValueOnce({ text: '留意已知事实。' })
    .mockImplementation(async () => {
      expect(view.get('[data-testid="reverse-hint"] span').text()).toBe('留意已知事实。')
      return { text: null }
    })
  await vi.advanceTimersByTimeAsync(1)
  expect(view.find('[data-testid="reverse-hint"]').exists()).toBe(false)
  await vi.advanceTimersByTimeAsync(1000)
  expect(hint.mock.calls).toEqual([['9', 1], ['9', 1], ['9', 1, true]])
  await vi.advanceTimersByTimeAsync(3000)
  expect(hint).toHaveBeenCalledTimes(3)
  view.unmount()
})

it('leaves a response that arrives during pause unconfirmed and displays it on resume', async () => {
  vi.useFakeTimers()
  let respond: (result: { text: string }) => void = () => {}
  const hint = vi.spyOn(simulationApi, 'reverseHint')
    .mockReturnValueOnce(new Promise(resolve => { respond = resolve }))
    .mockResolvedValueOnce({ text: '留意已知事实。' })
    .mockResolvedValue({ text: null })
  const view = turn(1, 0)
  await vi.advanceTimersByTimeAsync(1)
  await view.setProps({ active: false, hintDelayMs: null })
  respond({ text: '留意已知事实。' })
  await flushPromises()
  expect(hint.mock.calls).toEqual([['9', 1]])
  expect(view.find('[data-testid="reverse-hint"]').exists()).toBe(false)
  await view.setProps({ active: true, hintDelayMs: 0 })
  await vi.advanceTimersByTimeAsync(1)
  expect(view.get('[data-testid="reverse-hint"] span').text()).toBe('留意已知事实。')
  expect(hint.mock.calls).toEqual([['9', 1], ['9', 1], ['9', 1, true]])
  view.unmount()
})

it('restores the last completed dialogue until the current round has a line', async () => {
  vi.useFakeTimers()
  const left: LiveMessage = {
    id: '31', roundNo: 1, speaker: 'SCAMMER', content: '这是我的来意。', actionText: null,
    presentationStatus: 'COMPLETED', presentationCompletedAt: '', presentationErrorCode: null,
    savedAt: '', audioUrl: null, audioDurationMs: null, segments: [],
  }
  const right: LiveMessage = { ...left, id: '32', speaker: 'VICTIM', content: '我会核实信息。' }
  const waiting = state(2)
  waiting.reverse!.previousMessages = [left, right]
  const current = vi.spyOn(simulationApi, 'state').mockResolvedValue(waiting)
  const audio = vi.spyOn(audioTracks, 'createAudioTrack')
  await router.push('/simulation?reverseSession=9')
  const view = mount(RouterView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="simulation-stage"]').text()).toContain('第 1 轮回顾')
  expect(view.get('[data-testid="bubble-left"]').text()).toBe(left.content)
  expect(view.get('[data-testid="bubble-right"]').text()).toBe(right.content)
  expect(view.get('textarea').element.value).toBe('')
  current.mockResolvedValue({ ...waiting, stateVersion: '4', currentRound: {
    ...waiting.currentRound!, phase: 'VICTIM_GENERATING',
    messages: [{ ...left, id: '33', roundNo: 2, content: '我再补充一点。' }],
  } })
  await vi.advanceTimersByTimeAsync(1500)
  expect(view.get('[data-testid="bubble-left"]').text()).toBe('我再补充一点。')
  expect(view.find('[data-testid="bubble-right"]').exists()).toBe(false)
  expect(audio).not.toHaveBeenCalled()
  view.unmount()
})

it.each([true, false])('reconciles the same audio and a timed-out receipt (server applied = %s)', async applied => {
  vi.useFakeTimers()
  const line: LiveMessage = {
    id: '31', roundNo: 1, speaker: 'SCAMMER', content: '我们先核对已知事实。', actionText: null,
    presentationStatus: 'PRESENTING', presentationCompletedAt: null, presentationErrorCode: null,
    savedAt: '', audioUrl: '/anti.scam/v1/simulations/9/messages/31/audio', audioDurationMs: 800, segments: [],
  }
  const waiting = state(1)
  waiting.currentRound!.phase = 'SCAMMER_PRESENTING'
  waiting.currentRound!.messages = [line]
  const acknowledged: SimulationState = {
    ...waiting, stateVersion: '4', currentRound: {
      ...waiting.currentRound!, phase: 'VICTIM_GENERATING',
      messages: [{ ...line, presentationStatus: 'COMPLETED' }],
    },
  }
  const offline = new ApiError(0, 'NETWORK_ERROR', '暂时离线')
  const current = vi.spyOn(simulationApi, 'state').mockResolvedValue(waiting)
  const receipt = vi.spyOn(simulationApi, 'presentMessage').mockImplementationOnce(async () => {
    if (applied) current.mockResolvedValue(acknowledged)
    throw offline
  }).mockImplementation(async () => {
    current.mockResolvedValue(acknowledged)
    return { effect: 'APPLIED', state: acknowledged }
  })
  let error = () => {}, ended = () => {}
  const audio = {
    play: vi.fn().mockResolvedValue(undefined),
    recover: vi.fn().mockRejectedValueOnce(offline).mockResolvedValue(undefined),
    pause: vi.fn(), destroy: vi.fn(), currentMs: 0, ended: false, muted: false,
    onError: (callback: () => void) => { error = callback },
    onEnded: (callback: () => void) => { ended = callback },
  }
  const createAudio = vi.spyOn(audioTracks, 'createAudioTrack').mockReturnValue(audio)
  await router.push('/simulation?reverseSession=9')
  const view = mount(RouterView, { global: { plugins: [router] } })
  await flushPromises()
  expect(createAudio).toHaveBeenCalledTimes(1)
  current.mockRejectedValueOnce(offline)
  audio.currentMs = 420
  error()
  await vi.advanceTimersByTimeAsync(650)
  expect(audio.recover).not.toHaveBeenCalled()
  await vi.advanceTimersByTimeAsync(1300)
  expect(audio.recover.mock.calls).toEqual([[420], [420]])
  expect(receipt).not.toHaveBeenCalled()
  ended()
  await vi.advanceTimersByTimeAsync(1950)
  expect(createAudio).toHaveBeenCalledTimes(1)
  expect(receipt).toHaveBeenCalledTimes(applied ? 1 : 2)
  for (const call of receipt.mock.calls) expect(call).toEqual(['9', '31', { status: 'COMPLETED' }, true])
  view.unmount()
})

it('keeps the authored draft through profile toggles and reuses the key after a lost response', async () => {
  const submit = vi.spyOn(simulationApi, 'submitReverse')
    .mockRejectedValueOnce(new ApiError(0, 'NETWORK_ERROR', '离线'))
    .mockResolvedValue({ inputId: '31', roundNo: 1 })
  const view = turn(1, null)
  await view.get('textarea').setValue('我们先核对已知事实。')
  expect(view.get('details').element.open).toBe(true)
  view.get('details').element.open = false
  await view.get('details').trigger('toggle')
  view.get('details').element.open = true
  expect(view.get('textarea').element.value).toBe('我们先核对已知事实。')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(view.get('textarea').element.value).toBe('我们先核对已知事实。')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(submit.mock.calls[0]).toEqual(submit.mock.calls[1])
  expect(view.find('textarea').exists()).toBe(false)
  view.unmount()
})

it.each(['FULL', 'PARTIAL'] as const)('renders the %s reverse report without sharing, risk scores or a partial verdict', async kind => {
  const ran = state(1)
  const outcome = kind === 'FULL' ? { code: 'VICTIM_WIN' as const, displayText: '你输了', reason: '虚构演练结果', limitReason: null } : null
  const report: ReportView = {
    sessionId: '9', simulationStatus: kind === 'FULL' ? 'FINISHED' : 'INTERRUPTED',
    unavailableReason: null, outcome, report: null, content: null, riskSeries: [],
    reverse: { kind, completeRounds: 1, endReason: 'NATURAL_END', funds, flows: [],
      rounds: [{ roundNo: 1, traineeLine: '核对事实', victimLine: '我先考虑。', observation: '确认信息来源。' }] },
  }
  vi.spyOn(simulationApi, 'state').mockResolvedValue(ran)
  vi.spyOn(reportApi, 'view').mockResolvedValue(report)
  await router.push('/simulations/9/report')
  const view = mount(RouterView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="reverse-report"]').text()).toContain(kind === 'FULL' ? '完整复盘' : '部分复盘')
  expect(view.find('[data-testid="report-outcome"]').exists()).toBe(kind === 'FULL')
  expect(view.text()).not.toContain('受骗倾向分')
  expect(view.text()).not.toContain('累计模拟付款')
  expect(view.text()).not.toContain('生成视频')
  view.unmount()
})
