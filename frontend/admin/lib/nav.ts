/**
 * 跨视图的小状态（不引状态库）
 *
 * 存在的理由：后端没有「导入任务列表」接口，也没有「从书目直接跳到导入」的参数，
 * 所以「书目列表 → 去导入」只能靠内存里带一下 bookId。
 */
import { ref } from 'vue'

/** 从书目列表点「去导入」时带过去的目标书目 */
export const importTargetBookId = ref('')

/** 本机记录的导入任务（后端无列表接口，这里只做"最近用过的 taskId"） */
const RECENT_KEY = 'hm_admin_recent_tasks'

export interface RecentTask {
  taskId: string
  bookName: string
  status: string
  at: string
}

export function readRecentTasks(): RecentTask[] {
  try {
    const raw = localStorage.getItem(RECENT_KEY)
    const list = raw ? (JSON.parse(raw) as RecentTask[]) : []
    return Array.isArray(list) ? list.slice(0, 12) : []
  } catch {
    return []
  }
}

export function rememberTask(t: RecentTask): void {
  const list = readRecentTasks().filter((x) => x.taskId !== t.taskId)
  list.unshift(t)
  localStorage.setItem(RECENT_KEY, JSON.stringify(list.slice(0, 12)))
}

export function forgetTask(taskId: string): void {
  const list = readRecentTasks().filter((x) => x.taskId !== taskId)
  localStorage.setItem(RECENT_KEY, JSON.stringify(list))
}
