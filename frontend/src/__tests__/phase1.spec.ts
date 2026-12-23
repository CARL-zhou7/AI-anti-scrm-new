import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { csrf } from '../api/csrf'
import { authApi } from '../api/auth'
import { loginRole } from '../api/loginRole'
import { http, ApiError } from '../api/http'
import { homeApi } from '../api/home'
import HomeView from '../views/HomeView.vue'
import RegisterView from '../views/RegisterView.vue'

const success = (data: unknown, status = 200) => new Response(JSON.stringify({
  code: 'OK', message: '成功', data, requestId: 'test-request',
}), { status, headers: { 'Content-Type': 'application/json' } })

beforeEach(() => { csrf.clear(); loginRole.clear() })
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

describe('phase 1 smoke', () => {
  it('keeps the selected login role in this tab and gets csrf for the first write in that role', async () => {
    const fetcher = vi.fn()
      .mockResolvedValueOnce(success({ token: 'user-token', headerName: 'X-CSRF-TOKEN' }))
      .mockResolvedValueOnce(success({ id: '102', username: 'admin', role: 'ADMIN' }))
      .mockResolvedValueOnce(success({ id: '102', username: 'admin', role: 'ADMIN' }))
      .mockResolvedValueOnce(success({ token: 'admin-token', headerName: 'X-CSRF-TOKEN' }))
      .mockResolvedValueOnce(success({ loggedOut: true }))
    vi.stubGlobal('fetch', fetcher)
    await authApi.login({ username: 'admin', password: '123456' })
    expect(loginRole.current()).toBe('ADMIN')
    expect(fetcher).toHaveBeenCalledTimes(2)
    await authApi.me()
    await authApi.logout()
    expect(fetcher.mock.calls[2][1].headers['X-Login-Role']).toBe('ADMIN')
    expect(fetcher.mock.calls[3][1].headers['X-Login-Role']).toBe('ADMIN')
    expect(fetcher.mock.calls[4][1].headers['X-Login-Role']).toBe('ADMIN')
    expect(fetcher.mock.calls[4][1].headers['X-CSRF-TOKEN']).toBe('admin-token')
    expect(localStorage.getItem('login-role')).toBeNull()
  })

  it('keeps the successful login when the next csrf fetch fails', async () => {
    const account = { id: '101', username: '用户', role: 'USER' }
    const fetcher = vi.fn()
      .mockResolvedValueOnce(success({ token: 'guest' }))
      .mockResolvedValueOnce(success(account))
      .mockRejectedValueOnce(new Error('offline'))
    vi.stubGlobal('fetch', fetcher)
    await expect(authApi.login({ username: '用户', password: 'abc123' })).resolves.toEqual(account)
    await expect(http.post('/auth/logout')).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
    expect(loginRole.current()).toBe('USER')
    expect(csrf.current()).toBeNull()
  })

  it('discards a token from the old login without clearing the new login request', async () => {
    let oldResponse!: (value: Response) => void
    let newResponse!: (value: Response) => void
    const fetcher = vi.fn()
      .mockReturnValueOnce(new Promise<Response>(resolve => { oldResponse = resolve }))
      .mockReturnValueOnce(new Promise<Response>(resolve => { newResponse = resolve }))
    vi.stubGlobal('fetch', fetcher)
    const oldToken = expect(csrf.ensure()).rejects.toMatchObject({ code: 'SESSION_CHANGED' })
    csrf.clear()
    const current = csrf.ensure()
    oldResponse(success({ token: 'old' }))
    await oldToken
    expect(csrf.ensure()).toBe(current)
    newResponse(success({ token: 'new' }))
    await expect(current).resolves.toBe('new')
    expect(csrf.current()).toBe('new')
  })

  it('fetches one csrf for concurrent calls and refreshes it after login', async () => {
    const fetcher = vi.fn()
      .mockResolvedValueOnce(success({ token: 'before', headerName: 'X-CSRF-TOKEN' }))
      .mockResolvedValueOnce(success({ id: '101', username: '用户', role: 'USER' }))
      .mockResolvedValueOnce(success({ token: 'after', headerName: 'X-CSRF-TOKEN' }))
      .mockResolvedValueOnce(success({ loggedOut: true }))
    vi.stubGlobal('fetch', fetcher)
    expect(await Promise.all([csrf.ensure(), csrf.ensure()])).toEqual(['before', 'before'])
    expect(fetcher).toHaveBeenCalledTimes(1)
    await authApi.login({ username: '用户', password: ' abc123 ' })
    await http.post('/auth/logout')
    expect(fetcher.mock.calls[1][1].headers['X-CSRF-TOKEN']).toBe('before')
    expect(JSON.parse(fetcher.mock.calls[1][1].body).password).toBe(' abc123 ')
    expect(fetcher.mock.calls[3][1].headers['X-CSRF-TOKEN']).toBe('after')
  })

  it('surfaces field errors without retrying writes', async () => {
    const fetcher = vi.fn()
      .mockResolvedValueOnce(success({ token: 'token', headerName: 'X-CSRF-TOKEN' }))
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 'VALIDATION_FAILED', message: '请检查输入信息',
        data: { fieldErrors: [{ field: 'username', code: 'VALUE_INVALID', message: '用户名格式不正确' }] },
      }), { status: 400 }))
    vi.stubGlobal('fetch', fetcher)
    await expect(http.post('/auth/register', {})).rejects.toMatchObject({
      status: 400, code: 'VALIDATION_FAILED', fieldErrors: [{ field: 'username', code: 'VALUE_INVALID', message: '用户名格式不正确' }],
    })
    expect(fetcher).toHaveBeenCalledTimes(2)
  })

  it('renders server content and both entries; a news failure shows retry instead of empty news', async () => {
    vi.spyOn(homeApi, 'getHome').mockResolvedValue({ title: '服务端标题', introduction: '服务端介绍文案',
      newsState: 'EMPTY', entries: ['CONFIGURATION', 'HISTORY'] })
    const news = vi.spyOn(homeApi, 'getNews').mockResolvedValue([])
    const view = mount(HomeView, { global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    expect(view.get('[data-testid="home-introduction"]').text()).toBe('服务端介绍文案')
    expect(view.find('[data-testid="home-news-empty"]').exists()).toBe(true)
    expect(view.find('[data-testid="home-entry-history"]').exists()).toBe(true)
    expect(view.find('[data-testid="home-entry-configuration"]').exists()).toBe(true)
    view.unmount()
    news.mockRejectedValue(new ApiError(500, 'INTERNAL_ERROR', '资讯加载失败'))
    const failed = mount(HomeView, { global: { stubs: { RouterLink: true } } })
    await flushPromises()
    expect(failed.get('[data-testid="home-error"]').text()).toContain('资讯加载失败')
    expect(failed.find('[data-testid="home-news-empty"]').exists()).toBe(false)
    failed.unmount()
  })

  it('renders each news item as a link to its original article', async () => {
    vi.spyOn(homeApi, 'getHome').mockResolvedValue({ title: '平台首页', introduction: '平台介绍',
      newsState: 'AVAILABLE', entries: [] })
    vi.spyOn(homeApi, 'getNews').mockResolvedValue([
      { title: '警方拦截虚假理财诈骗', category: '真实案例', source: '市公安局',
        publishedAt: '2026-11-04', url: 'https://example.com/articles/1' },
      { title: '购物季防骗提醒', category: '防骗提醒', source: '市公安局',
        publishedAt: '2026-10-28', url: 'https://example.com/articles/2' },
    ])
    const view = mount(HomeView, { global: { stubs: { RouterLink: true } } })
    await flushPromises()
    const links = view.findAll('.news-card a')
    expect(links.map(link => link.attributes('href'))).toEqual([
      'https://example.com/articles/1', 'https://example.com/articles/2',
    ])
    expect(links[0].text()).toContain('警方拦截虚假理财诈骗')
    expect(links[0].text()).toContain('2026-11-04')
    expect(links[0].attributes('target')).toBe('_blank')
    expect(links[0].attributes('rel')).toContain('noopener')
    expect(view.find('[data-testid="home-news-empty"]').exists()).toBe(false)
    view.unmount()
  })

  it('refreshes original article links in place and stops polling when leaving home', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    vi.spyOn(homeApi, 'getHome').mockResolvedValue({ title: '平台首页', introduction: '平台介绍',
      newsState: 'EMPTY', entries: [] })
    const getNews = vi.spyOn(homeApi, 'getNews').mockResolvedValueOnce([]).mockResolvedValue([
      { title: '警方拦截虚假理财诈骗', category: '反诈新闻', source: '发布机构',
        publishedAt: '2026-12-01', url: 'https://example.com/articles/latest' },
    ])
    const view = mount(HomeView, { global: { stubs: { RouterLink: true } } })
    try {
      await flushPromises()
      expect(view.find('[data-testid="home-news-empty"]').exists()).toBe(true)
      await vi.advanceTimersByTimeAsync(60_000)
      expect(view.get('.news-card a').attributes('href')).toBe('https://example.com/articles/latest')
    } finally {
      view.unmount()
      await vi.advanceTimersByTimeAsync(60_000)
      vi.useRealTimers()
    }
    expect(getNews).toHaveBeenCalledTimes(2)
  })

  it('validates confirmation then returns to login without authenticating', async () => {
    const router = createRouter({ history: createMemoryHistory(), routes: [
      { path: '/register', component: RegisterView }, { path: '/login', component: { template: '<div>登录</div>' } },
    ] })
    await router.push('/register')
    const register = vi.spyOn(authApi, 'register').mockResolvedValue({
      account: { id: '101', username: '李雷', role: 'USER' }, nextAction: 'LOGIN',
    })
    const login = vi.spyOn(authApi, 'login')
    const view = mount(RegisterView, { global: { plugins: [createPinia(), router] } })
    await view.get('#username').setValue('李雷')
    await view.get('#password').setValue(' abc123 ')
    await view.get('#confirmPassword').setValue('abc123')
    await view.get('form').trigger('submit')
    expect(view.text()).toContain('两次密码输入不一致')
    expect(register).not.toHaveBeenCalled()
    await view.get('#confirmPassword').setValue(' abc123 ')
    await view.get('form').trigger('submit')
    await flushPromises()
    expect(register).toHaveBeenCalledWith({ username: '李雷', password: ' abc123 ', confirmPassword: ' abc123 ' })
    expect(router.currentRoute.value.fullPath).toBe('/login?registered=1')
    expect(login).not.toHaveBeenCalled()
    view.unmount()
  })
})
