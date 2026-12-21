import { createPinia } from 'pinia'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { chatApi, type Consent } from '../api/chat'
import { http } from '../api/http'
import { useChatConnection } from '../stores/chatConnection'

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
