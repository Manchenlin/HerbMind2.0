import { appLogin, adminLogin, appMe, type LoginResult } from './v3'

/**
 * 鉴权适配层（2026-12-03 切到新后端 backend3_0）
 *
 * 旧实现走 /api/biz/user/login（BFF + X-User-Id 注入）；新后端拆成两个入口：
 * 学习者 /api/app/auth/login、管理员 /api/admin/auth/login，二者互不通用
 * （学习者账号走管理端会 2001，管理员账号走学习端同样 2001）。
 *
 * 这里保持 LoginResp 形状不变，视图层不用跟着改。
 */

/** 用户公开信息（不含任何密码字段） */
export interface UserDto {
  id: string
  username: string
  role: string
  nickname: string
  avatar: string
}

export interface LoginResp {
  token: string
  user: UserDto
}

export type LoginRole = 'learner' | 'admin'

function toLoginResp(r: LoginResult): LoginResp {
  return {
    token: r.token,
    user: {
      id: r.user.userId,
      username: r.user.account,
      role: r.user.role,
      nickname: r.user.account,
      avatar: ''
    }
  }
}

/** 按身份登录：learner → /app/auth/login，admin → /admin/auth/login */
export async function loginByRole(
  role: LoginRole,
  account: string,
  password: string
): Promise<LoginResp> {
  const res = role === 'admin' ? await adminLogin(account, password) : await appLogin(account, password)
  return toLoginResp(res)
}

/** 登录（默认学习者入口，保持旧签名兼容） */
export function login(username: string, password: string) {
  return loginByRole('learner', username, password)
}

/**
 * 注册：新后端**没有注册接口**（账号由管理员创建，见接口文档 §5.4）。
 * 保留函数签名只为不破坏旧调用点，实际直接给出可读提示。
 */
export function register(_username: string, _password: string, _nickname?: string) {
  return Promise.reject(new Error('新后端未开放注册：学习者账号需由管理员创建后使用'))
}

/** 当前用户 */
export async function me(): Promise<UserDto> {
  const u = await appMe()
  return { id: u.userId, username: u.account, role: u.role, nickname: u.account, avatar: '' }
}
