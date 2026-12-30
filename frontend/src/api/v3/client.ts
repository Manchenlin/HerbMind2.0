/**
 * backend3（新单体后端）客户端
 * - 统一响应外壳 { code, msg, data }，以 code 为准
 * - token 单独存 v3_token，与旧 BFF 的 token 互不影响
 * - 开发期通过 Vite 代理 /v3api → http://localhost:8092
 */
const BASE = '/v3api'
const TOKEN_KEY = 'v3_token'
const USER_KEY = 'v3_user'

export class ApiError extends Error {
  code: number
  constructor(code: number, msg: string) {
    super(msg)
    this.code = code
  }
}

export function getToken(): string {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setSession(token: string, user?: unknown) {
  localStorage.setItem(TOKEN_KEY, token)
  if (user) localStorage.setItem(USER_KEY, JSON.stringify(user))
}

export function clearSession() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(USER_KEY)
}

export function currentUser(): { account?: string; role?: string } | null {
  const raw = localStorage.getItem(USER_KEY)
  if (!raw) return null
  try {
    return JSON.parse(raw)
  } catch {
    return null
  }
}

/**
 * 令牌是否已过期（只判 JWT 的 exp）：能解出 exp 就按它判，
 * 解不出（非 JWT 或格式不符）一律按未过期处理，交给服务端判定，避免误踢。
 */
export function isTokenExpired(token = getToken()): boolean {
  const payload = token.split('.')[1]
  if (!payload) return false
  try {
    const normalized = payload.replace(/-/g, '+').replace(/_/g, '/')
    const padded = normalized.padEnd(Math.ceil(normalized.length / 4) * 4, '=')
    const json = JSON.parse(new TextDecoder().decode(decodeBase64(padded)))
    return typeof json.exp === 'number' && json.exp * 1000 <= Date.now()
  } catch {
    return false
  }
}

function decodeBase64(value: string): Uint8Array {
  const binary = atob(value)
  return Uint8Array.from(binary, (c) => c.charCodeAt(0))
}

/** 会话失效后回登录页，并带上当前地址，登录成功后可原地返回 */
function redirectToLogin() {
  if (typeof location === 'undefined') return
  if (location.pathname.startsWith('/login')) return
  location.assign(`/login?redirect=${encodeURIComponent(location.pathname + location.search)}`)
}

type Envelope<T> = { code: number; msg: string; data: T }

export async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...(init.body ? { 'Content-Type': 'application/json' } : {}),
    ...(init.headers as Record<string, string> | undefined)
  }
  const token = getToken()
  if (token) headers.Authorization = `Bearer ${token}`

  let res: Response
  try {
    res = await fetch(BASE + path, { ...init, headers })
  } catch {
    throw new ApiError(5002, '连不上服务，请确认后端已启动')
  }

  let body: Envelope<T> | null = null
  try {
    body = (await res.json()) as Envelope<T>
  } catch {
    throw new ApiError(5001, '服务返回异常')
  }

  if (body.code === 2001) {
    clearSession()
    // 只清 token 不跳转的话，页面会停在原地显示"0 条 + 未登录"，要刷新一次才回登录页
    redirectToLogin()
    throw new ApiError(2001, body.msg || '登录已过期，请重新登录')
  }
  if (body.code !== 0) {
    throw new ApiError(body.code, body.msg || '请求失败')
  }
  return body.data
}

export function post<T>(path: string, payload: unknown): Promise<T> {
  return request<T>(path, { method: 'POST', body: JSON.stringify(payload) })
}
