/** 极简 toast：不引第三方库，挂一个固定容器即可 */
import { reactive } from 'vue'

export interface ToastItem {
  id: number
  text: string
  kind: 'info' | 'ok' | 'err'
}

export const toasts = reactive<ToastItem[]>([])

let seq = 0

export function toast(text: string, kind: ToastItem['kind'] = 'info', ms = 3200): void {
  const id = ++seq
  toasts.push({ id, text, kind })
  window.setTimeout(() => {
    const i = toasts.findIndex((t) => t.id === id)
    if (i >= 0) toasts.splice(i, 1)
  }, ms)
}

export function toastOk(text: string): void {
  toast(text, 'ok')
}

export function toastErr(text: string): void {
  toast(text, 'err', 5000)
}
