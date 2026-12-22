import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { membershipApi } from '../api/membership'
import { ApiError } from '../api/http'
import { csrf } from '../api/csrf'
import { loginRole } from '../api/loginRole'
import MembershipIndicator from '../components/MembershipIndicator.vue'
import AdminUsersView from '../views/AdminUsersView.vue'
import router from '../router'

afterEach(() => {
  csrf.clear()
  loginRole.clear()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('loads the current membership again on focus and keeps an unavailable result distinct from NONE', async () => {
  const mine = vi.spyOn(membershipApi, 'mine')
    .mockResolvedValueOnce({ userId: '7', status: 'NONE', version: '0' })
    .mockResolvedValueOnce({ userId: '7', status: 'ACTIVE', version: '1' })
    .mockResolvedValueOnce({ userId: '7', status: 'SUSPENDED', version: '2' })
    .mockRejectedValueOnce(new Error('offline'))
  const view = mount(MembershipIndicator)
  for (const label of ['未授予', '有效', '已暂停', '暂时无法查询']) {
    if (label !== '未授予') window.dispatchEvent(new Event('focus'))
    await flushPromises()
    expect(view.text()).toContain(label)
  }
  view.unmount()
  window.dispatchEvent(new Event('focus'))
  expect(mine).toHaveBeenCalledTimes(4)
})

it('uses the admin route and CSRF context, preserving decimal strings in requests', async () => {
  expect(router.resolve('/admin/users').meta.role).toBe('ADMIN')
  loginRole.set('ADMIN')
  const fetcher = vi.fn().mockImplementation(async (path: string) => ({
    ok: true, json: async () => ({ code: 'OK', data: path.endsWith('/auth/csrf') ? { token: 'fixture' } : {} }),
  }))
  vi.stubGlobal('fetch', fetcher)
  await membershipApi.users('x & y', 'abc')
  await membershipApi.change('9007199254740993', 'ACTIVE', 'verified', '0')
  expect(fetcher.mock.calls[0][0]).toBe('/anti.scam/v1/admin/users?query=x+%26+y&cursor=abc')
  expect(fetcher.mock.calls[1][1].headers).toMatchObject({ 'X-Login-Role': 'ADMIN' })
  expect(fetcher.mock.calls[2][0]).toBe('/anti.scam/v1/admin/users/9007199254740993/volunteer')
  expect(fetcher.mock.calls[2][1]).toMatchObject({ method: 'PUT', headers: { 'X-CSRF-TOKEN': 'fixture' } })
  expect(JSON.parse(fetcher.mock.calls[2][1].body)).toEqual({ status: 'ACTIVE', reason: 'verified', expectedVersion: '0' })
})

it('grants, suspends and restores with the last returned version and a required reason', async () => {
  vi.spyOn(membershipApi, 'users').mockResolvedValue({ items: [{ userId: '7', displayName: 'sample', version: '0' }] })
  const change = vi.spyOn(membershipApi, 'change').mockImplementation(async (userId, status, _, version) =>
    ({ userId, status, version: String(Number(version) + 1) }))
  const view = mount(AdminUsersView)
  await flushPromises()
  for (const [action, status, version] of [['授予', 'ACTIVE', '0'], ['暂停', 'SUSPENDED', '1'], ['恢复', 'ACTIVE', '2']]) {
    const button = view.get('.admin-record button')
    expect(button.text()).toContain(action)
    await button.trigger('click')
    expect(view.get('form.admin-inspector button').attributes('disabled')).toBeDefined()
    await view.get('textarea').setValue(' verified ')
    await view.get('form.admin-inspector').trigger('submit')
    await flushPromises()
    expect(change).toHaveBeenLastCalledWith('7', status, 'verified', version)
  }
  view.unmount()
})

it('refreshes after conflict without retrying a changed action or losing the reason', async () => {
  const user = { userId: '7', displayName: 'sample', version: '0' }
  const list = vi.spyOn(membershipApi, 'users').mockResolvedValueOnce({ items: [user] })
    .mockResolvedValueOnce({ items: [{ ...user, volunteerStatus: 'ACTIVE', version: '1' }] })
  const change = vi.spyOn(membershipApi, 'change').mockRejectedValue(new ApiError(409, 'VERSION_CONFLICT', 'changed'))
  const view = mount(AdminUsersView)
  await flushPromises()
  await view.get('.admin-record button').trigger('click')
  await view.get('textarea').setValue('keep')
  await view.get('form.admin-inspector').trigger('submit')
  await flushPromises()
  expect(list).toHaveBeenCalledTimes(2)
  expect(change).toHaveBeenCalledTimes(1)
  expect(view.get('[role=alert]').text()).toContain('核对')
  expect(view.get('textarea').element.value).toBe('keep')
  expect(view.get('.admin-record').text()).toContain('有效')
  view.unmount()
})

it('confirms passwords before resetting and removes the user only after deletion succeeds', async () => {
  vi.spyOn(membershipApi, 'users').mockResolvedValue({ items: [{ userId: '7', displayName: 'sample', version: '0' }] })
  const reset = vi.spyOn(membershipApi, 'resetPassword').mockResolvedValue(undefined)
  const remove = vi.spyOn(membershipApi, 'removeUser').mockResolvedValue(undefined)
  const view = mount(AdminUsersView)
  await flushPromises()
  const [, changePassword, deleteUser] = view.findAll('.admin-record button')
  await changePassword.trigger('click')
  const [password, confirmation] = view.findAll('input[type="password"]')
  await password.setValue('Password!7')
  await confirmation.setValue('Password!8')
  await view.get('form.admin-inspector').trigger('submit')
  expect(view.get('[role="alert"]').text()).toContain('两次密码输入不一致')
  expect(reset).not.toHaveBeenCalled()
  await confirmation.setValue('Password!7')
  await view.get('form.admin-inspector').trigger('submit')
  await flushPromises()
  expect(reset).toHaveBeenCalledWith('7', 'Password!7', 'Password!7')
  expect(view.find('input[type="password"]').exists()).toBe(false)
  await deleteUser.trigger('click')
  expect(view.get('form.admin-inspector').text()).toContain('已有投稿、评论、投票和演绎记录会保留')
  expect(remove).not.toHaveBeenCalled()
  await view.get('form.admin-inspector').trigger('submit')
  await flushPromises()
  expect(remove).toHaveBeenCalledExactlyOnceWith('7')
  expect(view.find('.admin-record').exists()).toBe(false)
  view.unmount()
})
