/**
 * 全局动效运行时（只做一件小事：让卡片的光斑跟着光标走）
 *
 * 为什么不用 :hover 的伪元素：
 * 卡片本身有 backdrop-filter 与半透明底色，用伪元素会额外叠一层合成层，
 * 页面上几十张卡片时明显掉帧。改成把坐标写进 CSS 变量、由背景图渐变读取，
 * 只有一张合成层，且鼠标停下就不再重绘。
 *
 * 只在「精确指针 + 允许动效」的设备上启用；触屏与减弱动效模式直接返回。
 */
const SPOT_SELECTOR = '.card,.rowitem,.bookcard,.stat,.case-card,.portal-card,.page-head'

let started = false

export function initMotion(): void {
  if (started) return
  started = true

  const finePointer = window.matchMedia('(hover: hover) and (pointer: fine)')
  const calm = window.matchMedia('(prefers-reduced-motion: reduce)')
  if (!finePointer.matches || calm.matches) return

  let hovered: HTMLElement | null = null
  let frame = 0
  let x = 0
  let y = 0

  const flush = () => {
    frame = 0
    if (!hovered) return
    hovered.style.setProperty('--mx', `${x}px`)
    hovered.style.setProperty('--my', `${y}px`)
  }

  const paint = () => {
    if (!hovered) return
    const box = hovered.getBoundingClientRect()
    x = lastX - box.left
    y = lastY - box.top
    if (!frame) frame = requestAnimationFrame(flush)
  }

  let lastX = 0
  let lastY = 0

  const onMove = (e: PointerEvent) => {
    lastX = e.clientX
    lastY = e.clientY

    const target = e.target as Element | null
    const next = (target?.closest?.(SPOT_SELECTOR) as HTMLElement | null) ?? null

    if (next !== hovered) {
      hovered?.classList.remove('is-lit')
      hovered = next
      if (hovered) {
        // 先同步落一次坐标，避免光斑从卡片左上角「飞」过来
        const box = hovered.getBoundingClientRect()
        hovered.style.setProperty('--mx', `${e.clientX - box.left}px`)
        hovered.style.setProperty('--my', `${e.clientY - box.top}px`)
        hovered.classList.add('is-lit')
      }
    }
    paint()
  }

  const clear = () => {
    hovered?.classList.remove('is-lit')
    hovered = null
    if (frame) cancelAnimationFrame(frame)
    frame = 0
  }

  document.addEventListener('pointermove', onMove, { passive: true })
  document.addEventListener('pointerdown', onMove, { passive: true })
  document.addEventListener('pointerleave', clear)
  window.addEventListener('blur', clear)
}
