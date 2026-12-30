/**
 * 管理端请求层
 *
 * 契约来自 03_后端接口文档_前端接入版.md §1：
 *   1) 任何响应都是 { code, msg, data } 外壳，HTTP 200 不代表成功，以 code 为准
 *   2) code !== 0 时 data 可能是 { traceId }，没有业务数据
 *   3) 401(2001) 清 token 回登录；403(2002) 只提示无权限，不要把人踢出去
 *
 * 与学习者端隔离：token 存 hm_admin_token，不碰学习者端的 `token` 键，
 * 两边可以同时开在两个标签页里互不影响。
 */

/** 接口前缀：默认走 vite 代理；静态托管时可用 ?api=http://localhost:8080/api */
const API_BASE: string = (() => {
  const q = new URLSearchParams(location.search).get('api')
  if (q) return q.replace(/\/$/, '')
  const injected = (window as unknown as { __HM_ADMIN_API__?: string }).__HM_ADMIN_API__
  return (injected || '/api').replace(/\/$/, '')
})()

export const TOKEN_KEY = 'hm_admin_token'
export const USER_KEY = 'hm_admin_user'

export interface AdminUser {
  userId: string
  account: string
  role: string
  /** 登录响应里的 expiresAt，带时区 */
  expiresAt?: string
}

/** 后端错误码全集（§1.3） */
export const ERR = {
  OK: 0,
  PARAM: 1001,
  PAGE: 1002,
  UNAUTHORIZED: 2001,
  FORBIDDEN: 2002,
  NOT_FOUND: 3001,
  EMPTY_SCOPE: 3002,
  CONTENT_BLOCKED: 3003,
  DUPLICATE: 3004,
  BAD_STATE: 3005,
  INTERNAL: 5001,
  DEPENDENCY: 5002
} as const

/** 后端错误码 → 默认提示（后端 msg 优先，这里只兜底） */
const ERR_TEXT: Record<number, string> = {
  1001: '参数不合法',
  1002: '分页参数越界',
  2001: '未登录或登录已失效',
  2002: '当前账号无权访问',
  3001: '目标不存在或已删除',
  3002: '所选范围内没有合格记录',
  3003: '内容安全检测未通过',
  3004: '请勿重复提交',
  3005: '当前状态不允许该操作',
  5001: '服务异常，请稍后重试',
  5002: '依赖服务不可用'
}

export class ApiError extends Error {
  code: number
  traceId?: string
  httpStatus?: number
  constructor(code: number, msg: string, traceId?: string, httpStatus?: number) {
    super(msg || ERR_TEXT[code] || '请求失败')
    this.name = 'ApiError'
    this.code = code
    this.traceId = traceId
    this.httpStatus = httpStatus
  }
  /** 是不是"业务校验不通过"（可以原地提示，不必清登录态） */
  get isBusiness(): boolean {
    return [1001, 1002, 3001, 3002, 3003, 3004, 3005].includes(this.code)
  }
}

export function getToken(): string {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function getUser(): AdminUser | null {
  const raw = localStorage.getItem(USER_KEY)
  if (!raw) return null
  try {
    return JSON.parse(raw) as AdminUser
  } catch {
    return null
  }
}

export function setSession(token: string, user: AdminUser): void {
  localStorage.setItem(TOKEN_KEY, token)
  localStorage.setItem(USER_KEY, JSON.stringify(user))
}

export function clearSession(): void {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(USER_KEY)
}

/** token 是否已过期（expiresAt 由后端给，带时区） */
export function sessionExpired(): boolean {
  const user = getUser()
  if (!user?.expiresAt) return false
  const at = Date.parse(user.expiresAt)
  return Number.isFinite(at) && at <= Date.now()
}

type Query = Record<string, string | number | boolean | null | undefined>

interface RequestOptions {
  method?: 'GET' | 'POST' | 'PATCH' | 'DELETE'
  query?: Query
  /** 普通对象按 JSON 发；FormData 原样发（浏览器自己带 boundary，不要手动设 Content-Type） */
  body?: unknown
  /** 默认 30s；导入接口是同步执行，调用方要显式放大到 ≥120s */
  timeoutMs?: number
}

function buildUrl(path: string, query?: Query): string {
  const url = API_BASE + path
  if (!query) return url
  const sp = new URLSearchParams()
  for (const [k, v] of Object.entries(query)) {
    if (v === undefined || v === null || v === '') continue
    sp.set(k, String(v))
  }
  const qs = sp.toString()
  return qs ? `${url}?${qs}` : url
}

/**
 * 统一请求。
 * 成功返回 data（已剥掉外壳）；失败抛 ApiError，调用方按 code 分支。
 */
export async function request<T>(path: string, opts: RequestOptions = {}): Promise<T> {
  const { method = 'GET', query, body, timeoutMs = 30_000 } = opts

  const headers: Record<string, string> = { Accept: 'application/json' }
  const token = getToken()
  if (token) headers.Authorization = `Bearer ${token}`

  let payload: BodyInit | undefined
  if (body instanceof FormData) {
    payload = body // 不要设 Content-Type
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }

  const ctrl = new AbortController()
  const timer = window.setTimeout(() => ctrl.abort(), timeoutMs)

  let res: Response
  try {
    res = await fetch(buildUrl(path, query), {
      method,
      headers,
      body: payload,
      signal: ctrl.signal
    })
  } catch (e) {
    window.clearTimeout(timer)
    const aborted = e instanceof DOMException && e.name === 'AbortError'
    throw new ApiError(
      aborted ? ERR.INTERNAL : 0,
      aborted ? `请求超时（${Math.round(timeoutMs / 1000)}s），服务可能仍在处理` : '网络异常，请检查后端是否已启动'
    )
  }
  window.clearTimeout(timer)

  const text = await res.text()
  let envelope: { code?: number; msg?: string; data?: unknown } | null = null
  try {
    envelope = text ? JSON.parse(text) : null
  } catch {
    envelope = null
  }

  const code = typeof envelope?.code === 'number' ? envelope.code : -1
  const data = envelope?.data as Record<string, unknown> | null | undefined

  // 401 且带 2001（或根本没外壳）→ 登录态失效
  if (res.status === 401 || code === ERR.UNAUTHORIZED) {
    clearSession()
    window.dispatchEvent(new CustomEvent('hm-admin-unauthorized'))
    throw new ApiError(ERR.UNAUTHORIZED, envelope?.msg || '登录已失效，请重新登录', undefined, res.status)
  }
  if (res.status === 403 || code === ERR.FORBIDDEN) {
    throw new ApiError(ERR.FORBIDDEN, envelope?.msg || '当前账号无权访问该接口', undefined, res.status)
  }

  if (code !== ERR.OK) {
    const traceId = data && typeof data.traceId === 'string' ? data.traceId : undefined
    throw new ApiError(
      code > 0 ? code : ERR.INTERNAL,
      envelope?.msg || (res.ok ? '接口返回了非预期内容' : `HTTP ${res.status}`),
      traceId,
      res.status
    )
  }

  return (data ?? null) as T
}

export const http = {
  get: <T>(path: string, query?: Query, timeoutMs?: number) => request<T>(path, { query, timeoutMs }),
  post: <T>(path: string, body?: unknown, timeoutMs?: number) =>
    request<T>(path, { method: 'POST', body, timeoutMs }),
  patch: <T>(path: string, body?: unknown) => request<T>(path, { method: 'PATCH', body }),
  del: <T>(path: string) => request<T>(path, { method: 'DELETE' }),
  upload: <T>(path: string, form: FormData, timeoutMs = 180_000) =>
    request<T>(path, { method: 'POST', body: form, timeoutMs })
}

export { API_BASE }
