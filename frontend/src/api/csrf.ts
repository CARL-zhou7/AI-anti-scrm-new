import { ApiError, request } from './http'
import type { CsrfToken } from './types'

let token: string | null = null
let pending: Promise<string> | null = null
let generation = 0

export const csrf = {
  ensure(): Promise<string> {
    if (token) return Promise.resolve(token)
    if (!pending) {
      const fetchToken = request<CsrfToken>('/auth/csrf').then(data => {
        if (pending !== fetchToken) throw new ApiError(0, 'SESSION_CHANGED', '登录状态已变化，请重试')
        token = data.token
        return token
      }).finally(() => { if (pending === fetchToken) pending = null })
      pending = fetchToken
    }
    return pending
  },
  refresh(rejectedToken = token): Promise<string> {
    if (token === rejectedToken) token = null
    return this.ensure()
  },
  clear(): void { generation++; token = null; pending = null },
  current(): string | null { return token },
  generation(): number { return generation },
}
