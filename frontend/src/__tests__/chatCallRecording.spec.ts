import { mount } from '@vue/test-utils'
import { nextTick, reactive } from 'vue'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import ChatCallBar from '../components/ChatCallBar.vue'
import ChatAnalysisPanel from '../components/ChatAnalysisPanel.vue'

const mocks = vi.hoisted(() => ({ chooseRecording: vi.fn(), action: vi.fn(), dismiss: vi.fn(), refresh: vi.fn(),
  callAnalysis: vi.fn(), analyze: vi.fn(), analysis: vi.fn() }))
let calls: ReturnType<typeof reactive<any>>
vi.mock('../stores/chatCalls', () => ({ useChatCalls: () => calls }))
vi.mock('../api/chat', () => ({ chatApi: mocks }))
beforeEach(() => {
  vi.useFakeTimers()
  vi.clearAllMocks()
  calls = reactive({ active: true, ownsCall: true, busy: false, error: '', ...mocks,
    current: { callId: '1', dialogId: '2', callerId: '3', calleeId: '4', peerUsername: '好友', version: '5',
      status: 'ACTIVE', recordingStatus: 'OFF', recordingEnabled: true, connectedAt: new Date().toISOString(), durationMs: 0 } })
})
afterEach(() => { vi.useRealTimers() })

it('asks after connection without recording automatically, and permits enabling after declining', async () => {
  const wrapper = mount(ChatCallBar)
  expect(wrapper.text()).toContain('是否愿意开启本次通话录音')
  expect(mocks.chooseRecording).not.toHaveBeenCalled()
  await wrapper.findAll('button').find(button => button.text() === '同意录音')!.trigger('click')
  expect(mocks.chooseRecording).toHaveBeenCalledWith(true)
  calls.current.recordingAgreed = false
  await nextTick()
  await wrapper.findAll('button').find(button => button.text() === '开启录音')!.trigger('click')
  expect(mocks.chooseRecording).toHaveBeenCalledTimes(2)
  wrapper.unmount()
})

it('stopping recording uses the separate stop command and preserves the hangup control', async () => {
  calls.current.recordingAgreed = true
  calls.current.recordingStatus = 'RECORDING'
  const wrapper = mount(ChatCallBar)
  await wrapper.findAll('button').find(button => button.text() === '停止录音，继续通话')!.trigger('click')
  expect(mocks.action).toHaveBeenCalledWith('STOP_RECORDING')
  expect(wrapper.findAll('button').some(button => button.text() === '挂断')).toBe(true)
  wrapper.unmount()
})

it('offers analysis after a recorded call ends and permits deferring it', async () => {
  calls.active = false
  calls.current.status = 'ENDED'
  calls.current.recordingStatus = 'FINALIZING'
  const wrapper = mount(ChatCallBar, { global: { stubs: { ChatCallRecording: true } } })
  expect(wrapper.text()).toContain('是否分析本次通话录音')
  await wrapper.findAll('button').find(button => button.text() === '稍后再说')!.trigger('click')
  expect(mocks.dismiss).toHaveBeenCalledOnce()
  wrapper.unmount()
})

it('submits a call source on consent and restores an existing task without duplicating it', async () => {
  mocks.callAnalysis.mockResolvedValue(null)
  mocks.analyze.mockResolvedValue({ analysisId: '8', status: 'QUEUED', version: '1', partial: false, gaps: [] })
  const wrapper = mount(ChatAnalysisPanel, { props: { callId: '1', startCall: true }, global: { stubs: { RouterLink: true } } })
  await vi.waitFor(() => expect(mocks.analyze).toHaveBeenCalledWith({ sourceType: 'CALL', callId: '1' }))
  wrapper.unmount()
  mocks.callAnalysis.mockResolvedValue({ analysisId: '8', status: 'COMPLETED', version: '1', partial: false, gaps: [] })
  const restored = mount(ChatAnalysisPanel, { props: { callId: '1', startCall: true }, global: { stubs: { RouterLink: true } } })
  await vi.waitFor(() => expect(restored.text()).toContain('处理完成'))
  expect(mocks.analyze).toHaveBeenCalledOnce()
  restored.unmount()
})
