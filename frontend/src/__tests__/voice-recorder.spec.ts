import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import VoiceRecorder from '../components/VoiceRecorder.vue'
import { http } from '../api/http'

class FakeMediaRecorder {
  static isTypeSupported = () => true
  mimeType: string
  ondataavailable: ((event: { data: Blob }) => void) | null = null
  onstop: (() => void) | null = null
  onerror: (() => void) | null = null
  state = 'inactive'
  constructor(_stream: unknown, options?: { mimeType?: string }) {
    this.mimeType = options?.mimeType || 'audio/webm'
  }
  start() { this.state = 'recording' }
  stop() {
    this.state = 'inactive'
    const blob = new Blob(['synthetic audio bytes'], { type: this.mimeType })
    this.ondataavailable?.({ data: blob })
    this.onstop?.()
  }
}

function microphone(overrides: { getUserMedia?: ReturnType<typeof vi.fn> } = {}) {
  const getUserMedia = overrides.getUserMedia || vi.fn().mockResolvedValue({
    getTracks: () => [{ stop: vi.fn() }],
  })
  Object.defineProperty(window.navigator, 'mediaDevices', {
    configurable: true,
    value: { getUserMedia },
  })
  vi.stubGlobal('MediaRecorder', FakeMediaRecorder)
  return getUserMedia
}

beforeEach(() => microphone())
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

it('uploads a private submission recording and emits the editable transcript', async () => {
  vi.stubGlobal('crypto', { getRandomValues: (bytes: Uint8Array) => bytes.fill(0xff) })
  const postForm = vi.spyOn(http, 'postForm').mockResolvedValue({
    transcriptId: '9', status: 'READY', expiresAt: '2026-12-09T00:00:00Z', text: '合成语音转写文本',
  } as never)
  const wrapper = mount(VoiceRecorder, { props: { text: '' } })
  await wrapper.get('[data-testid="voice-start"]').trigger('click')
  await flushPromises()
  expect(wrapper.find('[data-testid="voice-stop"]').exists()).toBe(true)
  await wrapper.get('[data-testid="voice-stop"]').trigger('click')
  await flushPromises()
  await flushPromises()

  expect(postForm).toHaveBeenCalledTimes(1)
  const form = postForm.mock.calls[0][1] as FormData
  expect(form.get('purpose')).toBe('SUBMISSION')
  expect(form.get('requestKey')).toBe('ffffffff-ffff-4fff-bfff-ffffffffffff')
  expect(wrapper.emitted('update:text')?.at(-1)).toEqual(['合成语音转写文本'])
  expect(wrapper.text()).toContain('转写完成')
})

it('keeps the form usable and reports a denied microphone', async () => {
  microphone({ getUserMedia: vi.fn().mockRejectedValue(new DOMException('denied', 'NotAllowedError')) })
  const postForm = vi.spyOn(http, 'postForm')
  const wrapper = mount(VoiceRecorder, { props: { text: '原有文字' } })
  await wrapper.get('[data-testid="voice-start"]').trigger('click')
  await flushPromises()

  expect(wrapper.text()).toContain('麦克风权限被拒绝')
  expect(wrapper.find('[data-testid="voice-start"]').exists()).toBe(true)
  expect(postForm).not.toHaveBeenCalled()
  expect(wrapper.props('text')).toBe('原有文字')
})

it('does not upload when the user cancels the recording', async () => {
  const postForm = vi.spyOn(http, 'postForm')
  const wrapper = mount(VoiceRecorder, { props: { text: '' } })
  await wrapper.get('[data-testid="voice-start"]').trigger('click')
  await flushPromises()
  await wrapper.get('[data-testid="voice-cancel"]').trigger('click')
  await flushPromises()

  expect(postForm).not.toHaveBeenCalled()
  expect(wrapper.text()).toContain('已取消录音')
})

it('ignores a cancelled upload even if it finishes during the next recording', async () => {
  let finishUpload!: (value: Awaited<ReturnType<typeof http.postForm>>) => void
  const postForm = vi.spyOn(http, 'postForm').mockImplementationOnce(
    () => new Promise(resolve => { finishUpload = resolve }),
  )
  const wrapper = mount(VoiceRecorder, { props: { purpose: 'REVERSE', maxSeconds: 60 } })
  await wrapper.get('[data-testid="voice-start"]').trigger('click')
  await flushPromises()
  expect(wrapper.get('[data-testid="voice-clock"]').text()).toContain('01:00')
  await wrapper.get('[data-testid="voice-stop"]').trigger('click')
  expect((postForm.mock.calls[0][1] as FormData).get('purpose')).toBe('REVERSE')
  await wrapper.get('[data-testid="voice-cancel-wait"]').trigger('click')
  await wrapper.get('[data-testid="voice-start"]').trigger('click')
  await flushPromises()

  finishUpload({ status: 'READY', transcriptId: '9', text: '已经取消的旧录音' })
  await flushPromises()
  expect(wrapper.emitted('transcribed')).toBeUndefined()
  expect(wrapper.find('[data-testid="voice-stop"]').exists()).toBe(true)
  wrapper.unmount()
})

it('shows a clear failure when ASR is not configured', async () => {
  vi.spyOn(http, 'postForm').mockResolvedValue({
    transcriptId: '9', status: 'FAILED', expiresAt: '2026-12-09T00:00:00Z', errorCode: 'ASR_NOT_CONFIGURED',
  } as never)
  const wrapper = mount(VoiceRecorder, { props: { text: '原有文字' } })
  await wrapper.get('[data-testid="voice-start"]').trigger('click')
  await flushPromises()
  await wrapper.get('[data-testid="voice-stop"]').trigger('click')
  await flushPromises()
  await flushPromises()

  expect(wrapper.text()).toContain('尚未配置')
  expect(wrapper.props('text')).toBe('原有文字')
  expect(wrapper.find('[data-testid="voice-start"]').exists()).toBe(true)
})

it('renders the compact mic with the private-storage tooltip', () => {
  const wrapper = mount(VoiceRecorder, { props: { text: '', compact: true, showResult: false } })
  expect(wrapper.find('.voice-head').exists()).toBe(false)
  const mic = wrapper.get('[data-testid="voice-start"]')
  expect(mic.element.tagName).toBe('BUTTON')
  expect(mic.find('svg').exists()).toBe(true)
  expect(mic.attributes('data-tooltip')).toContain('录音只保存在私有存储')
  expect(mic.attributes('aria-label')).toBe('开始录音')
})
