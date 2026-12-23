import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import VideoPanel from '../components/report/VideoPanel.vue'
import ShareView from '../views/ShareView.vue'
import { videoApi } from '../api/video'
import type { PublicVideo, VideoSummary } from '../api/types'

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { token: 'tok123' }, meta: {} }),
}))

const finished: VideoSummary = {
  videoId: '7', sessionId: '1', kind: 'FULL', renderStatus: 'SUCCEEDED', shareCheck: 'PASSED',
  label: 'AI 模拟', mediaUrl: '/anti.scam/v1/videos/7/media',
}

const partial: VideoSummary = { ...finished, kind: 'PARTIAL' }

beforeEach(() => {
  vi.useFakeTimers()
  Object.defineProperty(navigator, 'clipboard', {
    configurable: true,
    value: { writeText: vi.fn().mockResolvedValue(undefined) },
  })
})
afterEach(() => { vi.restoreAllMocks(); vi.useRealTimers(); vi.unstubAllEnvs(); vi.unstubAllGlobals(); localStorage.clear() })

const renderPanel = (video: VideoSummary | null = null, accountId = 'u1', eligible = true) =>
  mount(VideoPanel, { props: { video, sessionId: '1', accountId, eligible } })

it('never generates automatically, never shares automatically, and shares only on an explicit click', async () => {
  vi.stubGlobal('crypto', { getRandomValues: (bytes: Uint8Array) => bytes.fill(0xff) })
  const generate = vi.spyOn(videoApi, 'generate').mockResolvedValue({ ...finished, renderStatus: 'QUEUED' })
  const view = vi.spyOn(videoApi, 'view').mockResolvedValueOnce(finished)
  const share = vi.spyOn(videoApi, 'share').mockResolvedValue({ shareId: 's1', url: '/anti.scam/v1/shared-videos/tok123' })
  const revoke = vi.spyOn(videoApi, 'revokeShare').mockResolvedValue({ applied: true })
  const wrapper = renderPanel()
  await flushPromises()
  expect(generate).not.toHaveBeenCalled()
  expect(share).not.toHaveBeenCalled()

  await wrapper.get('[data-testid=video-generate]').trigger('click')
  await flushPromises()
  expect(generate).toHaveBeenCalledExactlyOnceWith('1', 'ffffffff-ffff-4fff-bfff-ffffffffffff')
  expect(wrapper.find('[data-testid=video-generating]').exists()).toBe(true)

  await vi.advanceTimersByTimeAsync(2000); await flushPromises()
  expect(view).toHaveBeenCalledTimes(1)
  expect(wrapper.get('[data-testid=video-modal-title]').text()).toBe('视频制作好了')
  // A successful render only shows the video. No public link exists until the user clicks 分享.
  expect(share).not.toHaveBeenCalled()
  expect(wrapper.find('[data-testid=video-share-link]').exists()).toBe(false)
  expect(wrapper.find('[data-testid=video-share-warning]').exists()).toBe(false)

  await wrapper.get('[data-testid=video-share]').trigger('click'); await flushPromises()
  expect(share).toHaveBeenCalledExactlyOnceWith('7', 'ffffffff-ffff-4fff-bfff-ffffffffffff')
  const link = wrapper.get('[data-testid=video-share-link]')
  expect(link.attributes('href')).toContain('/share/tok123')

  await wrapper.get('[data-testid=video-copy]').trigger('click'); await flushPromises()
  expect(navigator.clipboard.writeText).toHaveBeenCalledWith(expect.stringContaining('/share/tok123'))
  expect(wrapper.get('[data-testid=video-copied]').text()).toContain('已复制')

  await wrapper.get('[data-testid=video-revoke]').trigger('click'); await flushPromises()
  expect(revoke).toHaveBeenCalledWith('7', 's1')
  expect(wrapper.get('[data-testid=video-revoked]').text()).toContain('旧链接和媒体请求均已失效')
})

it('waits for the share check after the user asks to share, then reveals the link', async () => {
  vi.spyOn(videoApi, 'generate').mockResolvedValue({ ...finished, renderStatus: 'QUEUED', shareCheck: 'PENDING' })
  vi.spyOn(videoApi, 'view')
    .mockResolvedValueOnce({ ...finished, shareCheck: 'PENDING' })
    .mockResolvedValueOnce(finished)
  const share = vi.spyOn(videoApi, 'share')
    .mockResolvedValueOnce({ videoId: '7', shareCheck: 'PENDING' })
    .mockResolvedValueOnce({ shareId: 's1', url: '/anti.scam/v1/shared-videos/tok123' })
  const wrapper = renderPanel()
  await wrapper.get('[data-testid=video-generate]').trigger('click'); await flushPromises()
  await vi.advanceTimersByTimeAsync(2000); await flushPromises()
  expect(wrapper.get('[data-testid=video-share-checking]').text()).toContain('审核中')
  expect(wrapper.get('[data-testid=video-share]').attributes('disabled')).toBeUndefined()

  await wrapper.get('[data-testid=video-share]').trigger('click'); await flushPromises()
  expect(wrapper.get('[data-testid=video-share-pending]').text()).toContain('审核中')
  expect(wrapper.find('[data-testid=video-share-link]').exists()).toBe(false)

  await vi.advanceTimersByTimeAsync(2000); await flushPromises()
  expect(share).toHaveBeenCalledTimes(2)
  expect(wrapper.get('[data-testid=video-share-link]').attributes('href')).toContain('/share/tok123')
})

it('shows no generate entry for a rehearsal that is not a finished full rehearsal', async () => {
  const wrapper = renderPanel(null, 'u1', false)
  await flushPromises()
  expect(wrapper.find('[data-testid=video-card]').exists()).toBe(false)
  expect(wrapper.find('[data-testid=video-generate]').exists()).toBe(false)
})

it('keeps an older unfinished video playable but never sharable', async () => {
  const share = vi.spyOn(videoApi, 'share')
  const wrapper = renderPanel(partial)
  await flushPromises()
  expect(wrapper.find('[data-testid=video-player]').exists()).toBe(true)
  expect(wrapper.get('[data-testid=video-partial]').text()).toContain('仅本人可看')
  await wrapper.get('[data-testid=video-open]').trigger('click'); await flushPromises()
  expect(wrapper.get('[data-testid=video-modal-partial]').text()).toContain('不能分享')
  expect(wrapper.find('[data-testid=video-share]').exists()).toBe(false)
  expect(share).not.toHaveBeenCalled()
})

it('shows a failed render with a retry button', async () => {
  vi.spyOn(videoApi, 'generate').mockResolvedValue({ ...finished, renderStatus: 'FAILED', shareCheck: 'PENDING', failureReason: 'FFMPEG_UNAVAILABLE' })
  const retry = vi.spyOn(videoApi, 'retry').mockResolvedValue({ ...finished, renderStatus: 'QUEUED' })
  const wrapper = renderPanel()
  await wrapper.get('[data-testid=video-generate]').trigger('click'); await flushPromises()
  expect(wrapper.get('[data-testid=video-failed]').text()).toContain('未配置视频编码组件')
  await wrapper.get('[data-testid=video-retry]').trigger('click'); await flushPromises()
  expect(retry).toHaveBeenCalledTimes(1)
})

it('clears the previous account video state when the signed-in account changes', async () => {
  const wrapper = renderPanel(finished, 'u1')
  await flushPromises()
  expect(wrapper.find('[data-testid=video-player]').exists()).toBe(true)

  await wrapper.setProps({ accountId: 'u2' }); await flushPromises()
  expect(wrapper.find('[data-testid=video-player]').exists()).toBe(false)
  expect(wrapper.find('[data-testid=video-generate]').exists()).toBe(true)

  await wrapper.setProps({ accountId: 'u1', video: null }); await flushPromises()
  await wrapper.setProps({ video: { ...finished } }); await flushPromises()
  expect(wrapper.find('[data-testid=video-player]').exists()).toBe(true)
})

it('drops a late response from a request started under the previous account', async () => {
  vi.spyOn(videoApi, 'generate').mockResolvedValue({ ...finished, renderStatus: 'QUEUED' })
  const view = vi.spyOn(videoApi, 'view').mockResolvedValue(finished)
  const wrapper = renderPanel(null, 'u1')
  await wrapper.get('[data-testid=video-generate]').trigger('click'); await flushPromises()
  await wrapper.setProps({ accountId: 'u2' }); await flushPromises()
  await vi.advanceTimersByTimeAsync(4000); await flushPromises()
  expect(view).not.toHaveBeenCalled()
  expect(wrapper.find('[data-testid=video-player]').exists()).toBe(false)
  expect(wrapper.find('[data-testid=video-modal]').exists()).toBe(false)
})

it('plays a shared video anonymously and reports a revoked link as not found', async () => {
  const shared: PublicVideo = { label: 'AI 模拟', aiSimulated: true, mediaUrl: '/anti.scam/v1/shared-videos/tok123/media', shareId: 's1', videoId: '7' }
  vi.spyOn(videoApi, 'shared').mockResolvedValueOnce(shared)
  const wrapper = mount(ShareView, { global: { plugins: [createPinia()], stubs: ['RouterLink'] } }); await flushPromises()
  expect(wrapper.get('[data-testid=share-ai-label]').text()).toBe('AI 模拟')
  expect(wrapper.get('[data-testid=share-player]').attributes('src')).toContain('/shared-videos/tok123/media')
  expect(wrapper.text()).not.toContain('账号')
  wrapper.unmount()

  const { ApiError } = await import('../api/http')
  vi.spyOn(videoApi, 'shared').mockRejectedValueOnce(new ApiError(404, 'NOT_FOUND', '访问的资源不存在'))
  const revoked = mount(ShareView, { global: { plugins: [createPinia()], stubs: ['RouterLink'] } }); await flushPromises()
  expect(revoked.get('[data-testid=share-error]').text()).toContain('链接无效或已撤回')
})

it('marks a localhost share page as only reachable on this machine', async () => {
  const view = vi.spyOn(videoApi, 'view')
  const share = vi.spyOn(videoApi, 'share').mockResolvedValue({ shareId: 's1', url: '/anti.scam/v1/shared-videos/tok123' })
  const wrapper = renderPanel(finished)
  await flushPromises()
  await wrapper.get('[data-testid=video-open]').trigger('click'); await flushPromises()
  await wrapper.get('[data-testid=video-share]').trigger('click'); await flushPromises()
  expect(share).toHaveBeenCalledTimes(1)
  expect(wrapper.find('[data-testid=video-ready]').exists()).toBe(true)
  const hint = wrapper.get('[data-testid=video-share-local]')
  expect(hint.text()).toBe('此链接仅限本机打开。')
  expect(wrapper.get('[data-testid=video-share-link]').attributes('href')).toContain('localhost')
  expect(view).not.toHaveBeenCalled()
  wrapper.unmount()
})

it.each(['https', 'http'])('uses a configured %s site for the share page without the local-only hint', async (scheme) => {
  vi.stubEnv('VITE_PUBLIC_SITE_URL', scheme + '://share.example.com/app')
  vi.spyOn(videoApi, 'share').mockResolvedValue({ shareId: 's1', url: '/anti.scam/v1/shared-videos/tok123' })
  const wrapper = renderPanel(finished)
  await flushPromises()
  await wrapper.get('[data-testid=video-open]').trigger('click'); await flushPromises()
  await wrapper.get('[data-testid=video-share]').trigger('click'); await flushPromises()
  const link = wrapper.get('[data-testid=video-share-link]').attributes('href')!
  expect(link).toBe(scheme + '://share.example.com/share/tok123')
  expect(wrapper.find('[data-testid=video-share-local]').exists()).toBe(false)
  wrapper.unmount()
})

it('copies a configured HTTP link with the fallback when Clipboard API is unavailable', async () => {
  vi.stubEnv('VITE_PUBLIC_SITE_URL', 'http://share.example.com')
  const descriptor = Object.getOwnPropertyDescriptor(document, 'execCommand')
  const copy = vi.fn((command: string) =>
    command === 'copy' && (document.activeElement as HTMLTextAreaElement)?.value === 'http://share.example.com/share/tok123')
  Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined })
  Object.defineProperty(document, 'execCommand', { configurable: true, value: copy })
  const wrapper = renderPanel(finished)
  try {
    await flushPromises()
    await wrapper.get('[data-testid=video-open]').trigger('click'); await flushPromises()
    vi.spyOn(videoApi, 'share').mockResolvedValue({ shareId: 's1', url: '/anti.scam/v1/shared-videos/tok123' })
    await wrapper.get('[data-testid=video-share]').trigger('click'); await flushPromises()
    await wrapper.get('[data-testid=video-copy]').trigger('click'); await flushPromises()
    expect(copy).toHaveBeenCalledWith('copy')
    expect(wrapper.find('[data-testid=video-copied]').exists()).toBe(true)
  } finally {
    wrapper.unmount()
    if (descriptor) Object.defineProperty(document, 'execCommand', descriptor)
    else Reflect.deleteProperty(document, 'execCommand')
  }
})

it('stops after 60 status polls with an explicit unknown state and refreshes without generating', async () => {
  const running: VideoSummary = { ...finished, renderStatus: 'RUNNING', shareCheck: 'PENDING' }
  const view = vi.spyOn(videoApi, 'view').mockResolvedValue(running)
  const generate = vi.spyOn(videoApi, 'generate')
  const wrapper = renderPanel(running)
  await flushPromises()
  await vi.advanceTimersByTimeAsync(2000 * 60); await flushPromises()
  expect(view.mock.calls.length).toBe(60)
  expect(wrapper.find('[data-testid=video-generating]').exists()).toBe(false)
  expect(wrapper.get('[data-testid=video-status-unknown]').text()).toContain('暂未确认')
  const before = view.mock.calls.length
  await wrapper.get('[data-testid=video-refresh-status]').trigger('click'); await flushPromises()
  expect(view.mock.calls.length).toBe(before + 1)
  expect(generate).not.toHaveBeenCalled()
  wrapper.unmount()
})


it('keeps the original playable while updating and switches the same video to the new layout', async () => {
  const upgrade = vi.spyOn(videoApi, 'upgradeLayout')
    .mockResolvedValue({ ...finished, layoutUpgradeStatus: 'QUEUED' })
  vi.spyOn(videoApi, 'view').mockResolvedValue({ ...finished, layoutVersion: 3 })
  const wrapper = renderPanel({ ...finished, layoutUpgradeStatus: 'AVAILABLE' })
  await flushPromises()
  expect(upgrade).not.toHaveBeenCalled()
  await wrapper.get('[data-testid=video-upgrade-layout]').trigger('click'); await flushPromises()
  expect(upgrade).toHaveBeenCalledExactlyOnceWith('7')
  expect(wrapper.get('[data-testid=video-player]').attributes('src')).toBe('/anti.scam/v1/videos/7/media')
  await vi.advanceTimersByTimeAsync(2500); await flushPromises()
  expect(wrapper.get('[data-testid=video-player]').attributes('src')).toBe('/anti.scam/v1/videos/7/media?layout=3')
  expect(wrapper.find('[data-testid=video-upgrade-layout]').exists()).toBe(false)
  wrapper.unmount()
})

it('keeps the original after the update fails', async () => {
  vi.spyOn(videoApi, 'upgradeLayout').mockResolvedValue({ ...finished, layoutUpgradeStatus: 'QUEUED' })
  vi.spyOn(videoApi, 'view').mockResolvedValue({ ...finished, layoutUpgradeStatus: 'FAILED' })
  const wrapper = renderPanel({ ...finished, layoutUpgradeStatus: 'AVAILABLE' })
  await wrapper.get('[data-testid=video-upgrade-layout]').trigger('click'); await flushPromises()
  await vi.advanceTimersByTimeAsync(2500); await flushPromises()
  expect(wrapper.find('[data-testid=video-upgrade-layout]').exists()).toBe(true)
  expect(wrapper.get('[data-testid=video-player]').attributes('src')).toBe('/anti.scam/v1/videos/7/media')
  wrapper.unmount()
})
