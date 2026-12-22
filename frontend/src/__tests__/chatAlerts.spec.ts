import { expect, it, vi } from 'vitest'
import { mount, RouterLinkStub } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { nextTick } from 'vue'
import ChatAlerts from '../components/ChatAlerts.vue'
import { useChatConnection } from '../stores/chatConnection'

it('sounds once for each new received event and links to its chat destination', async () => {
  const start = vi.fn()
  const value = { setValueAtTime: vi.fn(), linearRampToValueAtTime: vi.fn(), exponentialRampToValueAtTime: vi.fn() }
  const gain = { gain: value, connect: vi.fn() }
  const ctx = { currentTime: 0, state: 'running', createGain: () => gain,
    createOscillator: () => ({ frequency: value, connect: () => gain, start, stop: vi.fn() }), close: async () => {} }
  vi.stubGlobal('AudioContext', class { constructor() { return ctx } })
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
  const pinia = createPinia()
  const wrapper = mount(ChatAlerts, { props: { accountId: '1' }, global: { plugins: [pinia], stubs: { RouterLink: RouterLinkStub } } })
  try {
    window.dispatchEvent(new Event('pointerup'))
    const connection = useChatConnection(pinia)
    const text = { messageId: '2', authorId: '1', dialogId: '3', seq: '1', sentAt: new Date().toISOString(),
      kind: 'TEXT', text: '不在弹窗展示正文' } as const
    connection.frame = { type: 'message.created', message: text }
    connection.frame = { type: 'contact.changed' }
    connection.frame = { type: 'notice.changed' }
    expect(start).not.toHaveBeenCalled()

    connection.frame = { type: 'message.created', message: { ...text, authorId: '4' } }
    connection.frame = { type: 'message.created', message: { ...text, authorId: '4' } }
    ctx.currentTime = 1
    connection.frame = { type: 'contact.changed', inviteId: '5', inviteStatus: 'PENDING', peerUsername: '友人' }
    ctx.currentTime = 2
    connection.frame = { type: 'notice.changed', noticeId: '6' }
    await nextTick()
    expect(start).toHaveBeenCalledTimes(3)
    expect(wrapper.text()).toContain('友人 发来了好友申请')
    expect(wrapper.text()).not.toContain(text.text)
    expect(wrapper.findAllComponents(RouterLinkStub).map(link => link.props('to'))).toEqual([
      { path: '/chat', query: { dialog: '3' } }, { path: '/chat', query: { panel: 'contacts' } },
      { path: '/chat', query: { panel: 'notices' } },
    ])
  } finally {
    wrapper.unmount()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  }
})
