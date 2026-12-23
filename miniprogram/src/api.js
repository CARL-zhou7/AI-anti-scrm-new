// The local default is the same Spring service targeted by the web proxy.
let isH5 = false
// #ifdef H5
isH5 = typeof window !== 'undefined'
// #endif
export const base = isH5 ? '/anti.scam/v1' : (import.meta.env?.VITE_MINIPROGRAM_API_BASE?.trim() || 'http://127.0.0.1:8100/anti.scam/v1').replace(/\/+$/, '')
const sessionKey = 'zhizha-session:' + base
let cookie
let csrf
let csrfRequest
let signedIn = false
let sessionGeneration = 0

export class ApiError extends Error {
  constructor(status, envelope) {
    super(envelope?.data?.fieldErrors?.map(field => field.message).join('；') || envelope?.message || '服务暂时不可用，请稍后重试')
    this.status = status
    this.code = envelope?.code
    this.data = envelope?.data
  }
}

function sessionCookie(response) {
  const header = Object.entries(response.header || {}).find(([key]) => key.toLowerCase() === 'set-cookie')?.[1]
  for (const value of [...(response.cookies || []), ...[].concat(header || [])].reverse()) {
    const match = /(?:^|,\s*)JSESSIONID=([^;,\s]*)/i.exec(value)
    if (match) return match[1] ? 'JSESSIONID=' + match[1] : ''
  }
}

function headers() {
  // H5 由浏览器自己管理 Cookie，手动设置 Cookie 头会被浏览器拦截。
  if (isH5) return {}
  if (cookie === undefined) {
    cookie = uni.getStorageSync(sessionKey) || ''
    signedIn = Boolean(cookie)
  }
  return cookie ? { Cookie: cookie } : {}
}

function resetSessionCache() {
  sessionGeneration++
  csrf = undefined
  csrfRequest = undefined
  assets.clear()
}

function confirmSession(generation) {
  if (generation !== sessionGeneration) throw new ApiError(0, { code: 'SESSION_CHANGED', message: '登录状态已变化，请重试' })
}

function clearSession() {
  resetSessionCache()
  cookie = ''
  signedIn = false
  uni.removeStorageSync(sessionKey)
}

async function request(path, method = 'GET', data, token) {
  const generation = sessionGeneration
  let response
  try {
    response = await uni.request({
      url: base + path, method, data,
      header: { ...headers(), ...(token ? { 'X-CSRF-TOKEN': token, 'Content-Type': 'application/json' } : {}) },
      timeout: 15000
    })
  } catch {
    throw new ApiError(0, { message: '网络连接失败，请检查后端连接后重试' })
  }
  confirmSession(generation)
  const updated = sessionCookie(response)
  if (updated !== undefined) {
    cookie = updated
    if (signedIn && cookie) uni.setStorageSync(sessionKey, cookie)
  }
  const body = response.data
  if (response.statusCode === 401 && body?.code === 'UNAUTHENTICATED' && path !== '/auth/login') {
    const redirect = signedIn && path !== '/auth/me'
    clearSession()
    if (redirect) uni.reLaunch({ url: '/pages/auth' })
  }
  if (response.statusCode >= 400 || body?.code !== 'OK') throw new ApiError(response.statusCode, body)
  return body.data
}

function token() {
  if (csrf) return Promise.resolve(csrf)
  if (!csrfRequest) {
    const generation = sessionGeneration
    const pending = request('/auth/csrf').then(value => {
      confirmSession(generation)
      csrf = value.token
      return csrf
    }).finally(() => { if (csrfRequest === pending) csrfRequest = undefined })
    csrfRequest = pending
  }
  return csrfRequest
}

export const get = path => request(path)
export async function write(path, data, method = 'POST') {
  const generation = sessionGeneration
  const current = await token()
  confirmSession(generation)
  try {
    return await request(path, method, data, current)
  } catch (error) {
    if (error.code !== 'CSRF_INVALID') throw error
    confirmSession(generation)
    if (csrf === current) csrf = undefined
    // A rejected CSRF check cannot have reached the controller.
    const refreshed = await token()
    confirmSession(generation)
    return request(path, method, data, refreshed)
  }
}

export async function login(data) {
  const account = await write('/auth/login', data)
  if (account.role !== 'USER') {
    clearSession()
    throw new Error('请使用普通用户账号登录知御')
  }
  if (!cookie && !isH5) throw new Error('未收到登录会话，请检查小程序网络配置')
  resetSessionCache()
  signedIn = true
  uni.setStorageSync(sessionKey, cookie)
  return account
}

export async function logout() {
  await write('/auth/logout')
  clearSession()
}

const assets = new Map()
const assetTtlMs = 5 * 60_000
export function asset(path) {
  if (!path) return Promise.resolve('')
  if (!path.startsWith('/anti.scam/v1/')) return Promise.reject(new Error('素材地址无效'))
  // H5 与后端同源，image 组件可以直接加载该地址（浏览器自动带 Cookie）。
  if (isH5) return Promise.resolve(path)
  const now = Date.now()
  for (const [key, entry] of assets) {
    if (entry.expiresAt <= now) assets.delete(key)
  }
  const cached = assets.get(path)
  if (cached) return cached.load
  const generation = sessionGeneration
  const load = uni.downloadFile({ url: base + path.slice('/anti.scam/v1'.length), header: headers(), timeout: 10000 })
    .then(result => {
      confirmSession(generation)
      if (result.statusCode !== 200) throw new Error('素材加载失败')
      return result.tempFilePath
    }).catch(error => {
      if (assets.get(path)?.load === load) assets.delete(path)
      throw error
    })
  assets.set(path, { load, expiresAt: now + assetTtlMs })
  return load
}

export function withCursor(path, cursor) {
  return cursor ? path + '?cursor=' + encodeURIComponent(cursor) : path
}

export const runPath = (id, suffix = '') => '/simulations/' + encodeURIComponent(id) + suffix
export const pageUrl = (page, id) => '/pages/' + page + '?id=' + encodeURIComponent(id)
