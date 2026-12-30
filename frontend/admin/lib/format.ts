/** 展示层的格式约定（文档 §1.5：时间是带时区 ISO；比率是 0～100 且两位小数） */

/** 2026-12-03T10:20:30+08:00 → 2026-12-03 10:20 */
export function fmtTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(
    d.getMinutes()
  )}:${p(d.getSeconds())}`
}

/** 只要日期 */
export function fmtDate(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

/** 0～100 的数值 → "12.50%"；null 显示 "未计算"（词表为空时后端确实给 null） */
export function fmtRate(v: number | null | undefined): string {
  if (v === null || v === undefined) return '未计算'
  return `${Number(v).toFixed(2)}%`
}

/** 相对时间：刚刚 / 12 分钟前 / 3 天前 */
export function fmtAgo(iso: string | null | undefined): string {
  if (!iso) return '—'
  const t = Date.parse(iso)
  if (Number.isNaN(t)) return iso
  const diff = Date.now() - t
  if (diff < 60_000) return '刚刚'
  const m = Math.floor(diff / 60_000)
  if (m < 60) return `${m} 分钟前`
  const h = Math.floor(m / 60)
  if (h < 24) return `${h} 小时前`
  const d = Math.floor(h / 24)
  if (d < 30) return `${d} 天前`
  return fmtDate(iso)
}

/** token 剩余时长，用于顶栏与侧栏显示 */
export function fmtRemain(expiresAt: string | null | undefined): string {
  if (!expiresAt) return '—'
  const t = Date.parse(expiresAt)
  if (Number.isNaN(t)) return '—'
  const ms = t - Date.now()
  if (ms <= 0) return '已过期'
  const m = Math.floor(ms / 60_000)
  if (m < 60) return `${m} 分钟`
  return `${Math.floor(m / 60)} 小时 ${m % 60} 分`
}

type Tone = 'ok' | 'warn' | 'err' | 'info' | 'brand' | 'line' | ''

/** 状态字符串 → 徽章配色（只做展示映射，不改变语义） */
export function toneOf(status: string | null | undefined): Tone {
  switch (status) {
    case '已完成':
    case '通过':
    case '已补':
    case '已修正':
    case '已入库':
      return 'ok'
    case '待审':
    case '待处理':
    case '待导入':
    case '待检':
    case '已检出':
    case '进行中':
    case '排队':
    case '解析中':
    case '切分中':
    case '标注中':
    case '质检中':
      return 'warn'
    case '失败':
    case '驳回':
    case '拦截':
    case '不可补':
    case '已停用':
      return 'err'
    case '已确认差异':
    case '已取消':
      return 'info'
    case '通过审核':
      return 'ok'
    default:
      return 'line'
  }
}

/** 七项门禁的结论是自由文本，只能按关键词着色 */
export function gateTone(text: string): Tone {
  if (/不通过|失败/.test(text)) return 'err'
  if (/告警|挂起|未计算|未确认|待人工/.test(text)) return 'warn'
  if (/通过|无|已完成/.test(text)) return 'ok'
  return 'line'
}

/** 文件体积 */
export function fmtSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(2)} MB`
}

/** JSON 明细折叠展示用 */
export function prettyJson(v: unknown): string {
  if (v === null || v === undefined) return '—'
  try {
    return JSON.stringify(v, null, 2)
  } catch {
    return String(v)
  }
}
