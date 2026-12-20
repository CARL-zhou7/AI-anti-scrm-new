import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { chatApi, type Transcript } from '../api/chat'
import ChatTranscript from '../components/ChatTranscript.vue'

afterEach(() => vi.restoreAllMocks())

it('keeps the entry informative when the feature is disabled without making a request', async () => {
  const start = vi.spyOn(chatApi, 'transcribe')
  const wrapper = mount(ChatTranscript, { props: { messageId: '7', available: false, own: false } })
  await flushPromises()
  expect(wrapper.text()).toContain('尚未启用')
  expect(start).not.toHaveBeenCalled()
  wrapper.unmount()
})

it('retries a failed job and displays the resulting text for the same voice message', async () => {
  const failed: Transcript = { transcriptId: '4', status: 'FAILED', utterances: [], gaps: [] }
  const ready: Transcript = { ...failed, status: 'READY', utterances: [
    { utteranceId: '5', text: '第一句。\n第二句。', startMs: 0, endMs: 900, quality: 'UNCERTAIN' },
  ] }
  const start = vi.spyOn(chatApi, 'transcribe').mockResolvedValueOnce(failed).mockResolvedValueOnce(ready)
  const wrapper = mount(ChatTranscript, { props: { messageId: '7', available: true, own: true } })
  await flushPromises()
  await wrapper.get('button').trigger('click')
  await flushPromises()
  expect(start.mock.calls).toEqual([['7', false], ['7', true]])
  expect(wrapper.get('p').text()).toBe(ready.utterances[0]!.text)
  expect(wrapper.classes()).toContain('chat-transcript-own')
  wrapper.unmount()
})
