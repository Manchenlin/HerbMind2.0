/**
 * 页头朱印。
 *
 * 全站 25 个子页面共用同一个 .page-head 纸签，印文按标题首字取：
 * 「典籍浏览」→ 典、「医案研读」→ 医、「知识图谱」→ 知。
 * 在这里统一注入，不必逐页改模板，新增页面自动有印。
 */
const CJK = /[\u4e00-\u9fa5]/

export function mountPageSeals(): void {
  // 等这一帧画完再取节点，路由切换时能拿到新页面的纸签
  requestAnimationFrame(() => {
    document.querySelectorAll<HTMLElement>('.page-head').forEach((head) => {
      if (head.querySelector('.page-seal')) return
      const title = head.querySelector('h1')?.textContent ?? ''
      const ch = Array.from(title.trim()).find((c) => CJK.test(c))
      if (!ch) return
      const seal = document.createElement('span')
      seal.className = 'page-seal'
      seal.textContent = ch
      seal.setAttribute('aria-hidden', 'true')
      head.appendChild(seal)
    })
  })
}
