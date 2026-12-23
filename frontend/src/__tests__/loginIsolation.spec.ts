import { afterEach, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import App from '../App.vue'
import { authApi } from '../api/auth'
import { apiUrl } from '../api/http'
import { loginRole } from '../api/loginRole'
import router from '../router'
import { useAuthStore } from '../stores/auth'

afterEach(() => { vi.restoreAllMocks(); loginRole.clear(); window.history.replaceState(null, '', '/') })

it('keeps all authenticated demo resources in the administrator session scope', () => {
  const paths = ['/simulations', '/simulations/5/events', '/community-experiences?topicId=1',
    '/community-experiences/admitted%3A30', '/voice-transcripts', '/voice-transcripts/8']
  loginRole.set('ADMIN')
  for (const path of paths) expect(apiUrl(path)).toBe('/anti.scam/v1/admin' + path)
  expect(apiUrl('/scenarios')).toBe('/anti.scam/v1/admin/demo/content/scenarios')
  expect(apiUrl('/avatars/portrait')).toBe('/anti.scam/v1/admin/demo/content/avatars/portrait')
  loginRole.set('USER')
  for (const path of paths) expect(apiUrl(path)).toBe('/anti.scam/v1' + path)
})

it('removes a private full-screen page even when its leave guard blocks navigation', async () => {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.account = { id: '102', username: 'admin', role: 'ADMIN' }
  auth.ready = true
  vi.spyOn(window, 'scrollTo').mockImplementation(() => undefined)
  const allowLeave = vi.fn(() => false)
  const removeRoute = router.addRoute({
    path: '/fullscreen-isolation-test', name: 'fullscreen-isolation-test',
    meta: { role: 'ADMIN', fullscreen: true }, component: defineComponent({
      setup() {
        onBeforeRouteLeave(allowLeave)
        return () => h('div', { 'data-testid': 'private-stage' }, '上一账号的演绎')
      },
    }),
  })
  await router.push('/fullscreen-isolation-test')
  const app = mount(App, { global: { plugins: [pinia, router] } })
  expect(app.find('[data-testid="private-stage"]').exists()).toBe(true)
  window.dispatchEvent(new Event('session-expired'))
  await flushPromises()
  expect(allowLeave).toHaveBeenCalled()
  expect(app.find('[data-testid="private-stage"]').exists()).toBe(false)
  app.unmount()
  await router.push('/login')
  removeRoute()
})

it('keeps direct registration open when the initial session check returns 401', async () => {
  setActivePinia(createPinia())
  vi.spyOn(window, 'scrollTo').mockImplementation(() => undefined)
  vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(
    JSON.stringify({ code: 'UNAUTHENTICATED', message: '未登录', data: null }), { status: 401 },
  ))
  await router.push('/register')
  expect(router.currentRoute.value.path).toBe('/register')
})

it('lets a fresh login tab choose another account and restores administrator pages in their own scope', async () => {
  setActivePinia(createPinia())
  vi.spyOn(window, 'scrollTo').mockImplementation(() => undefined)
  loginRole.clear()
  const me = vi.spyOn(authApi, 'me').mockResolvedValue({ id: '102', username: 'admin', role: 'ADMIN' })
  await router.push('/login')
  expect(router.currentRoute.value.path).toBe('/login')
  expect(me).not.toHaveBeenCalled()
  await router.push('/admin/scammers')
  expect(me).toHaveBeenCalledOnce()
  expect(loginRole.current()).toBe('ADMIN')
  expect(router.currentRoute.value.path).toBe('/admin/scammers')
})

it('requires six practice values and reveals the result without sending or keeping them', async () => {
  const pinia = createPinia()
  setActivePinia(pinia)
  vi.spyOn(window, 'scrollTo').mockImplementation(() => undefined)
  const fetch = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(
    JSON.stringify({ code: 'UNAUTHENTICATED', message: '未登录', data: null }), { status: 401 },
  ))
  await router.push('/login')
  const app = mount(App, { global: { plugins: [pinia, router] } })
  expect(app.get('.auth-switch a').attributes('href')).toBe('/register')
  await app.get('a[href="/register/practice"]').trigger('click'); await flushPromises()
  fetch.mockClear()

  const form = app.get<HTMLFormElement>('form').element
  const inputs = app.findAll<HTMLInputElement>('form input')
  expect(inputs).toHaveLength(6)
  form.requestSubmit(); await flushPromises()
  expect(router.currentRoute.value.path).toBe('/register/practice')
  for (const input of inputs) await input.setValue('演示资料')
  expect([...new FormData(form)]).toEqual([])
  form.requestSubmit(); await flushPromises()

  expect(router.currentRoute.value.fullPath).toBe('/register/practice/result')
  expect(app.text()).toContain('哈哈哈！你被骗啦！')
  expect(app.get('.form-submit').attributes('href')).toBe('/register')
  expect(inputs.every(input => input.element.value === '')).toBe(true)
  expect(fetch).not.toHaveBeenCalled()
  app.unmount()
})
