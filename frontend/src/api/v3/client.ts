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
