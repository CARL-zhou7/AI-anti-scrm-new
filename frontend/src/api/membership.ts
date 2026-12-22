import { http } from './http'

type Status = 'ACTIVE' | 'SUSPENDED'
export interface Membership { userId: string; status: Status | 'NONE'; version: string }
export interface ListedUser { userId: string; displayName: string; volunteerStatus?: Status; version: string }
interface UserPage { items: ListedUser[]; nextCursor?: string }

export const statusLabel = { NONE: '未授予', ACTIVE: '有效', SUSPENDED: '已暂停' }

export const membershipApi = {
  mine: () => http.get<Membership>('/me/membership'),
  users(query: string, cursor?: string) {
    const params = new URLSearchParams()
    if (query) params.set('query', query)
    if (cursor) params.set('cursor', cursor)
    return http.get<UserPage>('/admin/users' + (params.size ? '?' + params : ''))
  },
  change(userId: string, status: Status, reason: string, expectedVersion: string) {
    return http.put<Membership & { status: Status }>(`/admin/users/${userId}/volunteer`, { status, reason, expectedVersion })
  },
  resetPassword(userId: string, password: string, confirmPassword: string) {
    return http.put<void>(`/admin/users/${userId}/password`, { password, confirmPassword })
  },
  removeUser(userId: string) {
    return http.remove<void>(`/admin/users/${userId}`)
  },
}
