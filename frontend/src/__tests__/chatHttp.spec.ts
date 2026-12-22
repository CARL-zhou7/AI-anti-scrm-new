import { createPinia } from 'pinia'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { chatApi, type Consent } from '../api/chat'
import { http } from '../api/http'
import VoiceRecorder from '../components/VoiceRecorder.vue'
import { useAuthStore } from '../stores/auth'
import { useChatConnection } from '../stores/chatConnection'
import ChatView from '../views/ChatView.vue'

beforeEach(() => {
  vi.stubGlobal('crypto', {
    getRandomValues: (bytes: Uint8Array) => bytes.fill(0xff),
  })
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

const fallbackUuid = 'ffffffff-ffff-4fff-bfff-ffffffffffff'

it('submits chat consent when randomUUID is unavailable', async () => {
  const consent: Consent = {
    recording: false, transcription: false, analysis: false,
    policyVersion: '1', version: '0', requiresReview: true,
  }
  const saved = { ...consent, requiresReview: false, version: '1' }
  const put = vi.spyOn(http, 'put').mockResolvedValue(saved)

  await expect(chatApi.confirm(consent)).resolves.toEqual(saved)
  expect(put).toHaveBeenCalledWith('/chat/consent', {
    recording: false, transcription: false, analysis: false,
    policyVersion: '1', expectedVersion: '0', requestKey: fallbackUuid,
  })
})

it('queues a text message with a valid request key when randomUUID is unavailable', () => {
  const chat = useChatConnection(createPinia())

  chat.enqueue('7', '你好')

  expect(chat.pending).toEqual([{ dialogId: '7', text: '你好', requestKey: fallbackUuid }])
})

it('shows a microphone next to Send and inserts chat dictation without sending', async () => {
  const pinia = createPinia()
  useAuthStore(pinia).account = { id: '7', username: 'sample', role: 'USER' }
  const chat = useChatConnection(pinia)
  vi.spyOn(chat, 'start').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  chat.status = 'ready'
  const enqueue = vi.spyOn(chat, 'enqueue')
  const empty = { items: [], hasMore: false }
  vi.spyOn(chatApi, 'consent').mockResolvedValue({
    recording: false, transcription: false, analysis: false, policyVersion: '1', version: '1', requiresReview: false,
  })
  vi.spyOn(chatApi, 'processing').mockResolvedValue({
    transcription: true, analysis: false, rtcEnabled: false, transcriptionProvider: 'ASR', analysisProvider: '',
  })
  vi.spyOn(chatApi, 'dialogs').mockResolvedValue({ ...empty, items: [
    { dialogId: '8', peer: { userId: '9', username: 'friend' }, active: true, lastSeq: '0', readSeq: '0', peerReadSeq: '0', unreadCount: 0 },
  ] })
  vi.spyOn(chatApi, 'friends').mockResolvedValue(empty)
  vi.spyOn(chatApi, 'invites').mockResolvedValue(empty)
  vi.spyOn(chatApi, 'notices').mockResolvedValue({ ...empty, unreadCount: 0 })
  vi.spyOn(chatApi, 'messages').mockResolvedValue({ ...empty, throughSeq: '0', scannedThrough: '0' })
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/chat', component: ChatView }] })
  await router.push('/chat?dialog=8')
  const view = mount(ChatView, { global: { plugins: [pinia, router] } })
  try {
    await flushPromises()
    const actions = view.get('.chat-send-actions')
    const recorder = actions.getComponent(VoiceRecorder)
    const mic = actions.get('button[aria-label="语音输入"]')
    expect(mic.find('svg').exists()).toBe(true)
    expect(recorder.props('purpose')).toBe('CHAT')
    expect(actions.get('.chat-send-button').text()).toBe('发送')

    const draft = view.get<HTMLTextAreaElement>('textarea[aria-label="输入消息"]')
    await draft.setValue('前后')
    draft.element.setSelectionRange(1, 1)
    recorder.vm.$emit('activity', true)
    await draft.trigger('keydown', { key: 'Enter' })
    expect(enqueue).not.toHaveBeenCalled()
    recorder.vm.$emit('transcribed', '转写文字')
    recorder.vm.$emit('activity', false)
    await flushPromises()
    expect(draft.element.value).toBe('前转写文字后')
    expect(enqueue).not.toHaveBeenCalled()
    await view.get('form.chat-compose').trigger('submit')
    expect(enqueue).toHaveBeenCalledWith('8', '前转写文字后')
  } finally {
    view.unmount()
  }
})
