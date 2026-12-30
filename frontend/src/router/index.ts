import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { mountPageSeals } from '@/utils/seal'
import { getToken, isTokenExpired } from '@/api/v3/client'

/**
 * 完整页面清单（对齐 03 信息架构）。
 * 域1（内容域）、域2（成长域）、域3（智能域）的页面均已接入真实组件，本数组当前为空。
 * 后续新增页面先在此登记「负责人 + 原型文件名」，占位页会据此提示该照哪个原型做，
 * 这样三个人做出来的页面不会跑偏。
 */
const PAGES: Array<{ path: string; title: string; owner: string; proto: string }> = [
  // 暂无待实现页面：三个域的页面均已实现，见下方 routes 中「已实现」各段
]

const routes: RouteRecordRaw[] = [
  // ================= 域1 内容域（已实现） =================
  {
    path: '/',
    name: 'books',
    component: () => import('@/views/BookPickerView.vue'),
    meta: { title: '首页', owner: '域1', proto: 'index.html' }
  },
  {
    path: '/home',
    name: 'home',
    component: () => import('@/views/HomeView.vue'),
    meta: { title: '首页', owner: '域1', proto: 'index.html' }
  },
  {
    // 旧入口「书架 · 语料库」已由 /apply 取代，保留重定向避免旧链接 404
    path: '/shelf',
    redirect: '/apply'
  },
  {
    path: '/apply',
    name: 'apply',
    component: () => import('@/views/ApplyView.vue'),
    meta: { title: '申请书目', owner: '域1', proto: 'shelf.html' }
  },
  {
    path: '/library',
    name: 'library',
    component: () => import('@/views/LibraryView.vue'),
    meta: { title: '典籍浏览', owner: '域1', proto: 'library.html' }
  },
  {
    path: '/node/:id',
    name: 'node',
    component: () => import('@/views/NodeView.vue'),
    meta: { title: '目录节点', owner: '域1', proto: 'library.html' }
  },
  {
    path: '/formula/:id',
    name: 'formula',
    component: () => import('@/views/FormulaView.vue'),
    meta: { title: '方剂详情', owner: '域1', proto: 'formula.html' }
  },
  {
    path: '/case/:id',
    name: 'case',
    component: () => import('@/views/CaseView.vue'),
    meta: { title: '案例详情', owner: '域1', proto: 'case.html' }
  },
  {
    path: '/cases',
    name: 'cases',
    component: () => import('@/views/CaseLibraryView.vue'),
    meta: { title: '医案研读', owner: '域1', proto: 'case.html' }
  },
  {
    path: '/quote/:id',
    name: 'quote',
    component: () => import('@/views/QuoteView.vue'),
    meta: { title: '条文详情', owner: '域1', proto: 'quote.html' }
  },
  {
    path: '/search',
    name: 'search',
    component: () => import('@/views/SearchView.vue'),
    meta: { title: '检索工作台', owner: '域1', proto: 'search.html' }
  },
  {
    path: '/search/result',
    name: 'search-result',
    component: () => import('@/views/SearchResultView.vue'),
    meta: { title: '结果分面', owner: '域1', proto: 'search-result.html' }
  },
  {
    path: '/search/quote-index',
    name: 'quote-index',
    component: () => import('@/views/QuoteIndexView.vue'),
    meta: { title: '条文反向索引', owner: '域1', proto: 'search-result.html' }
  },
  {
    path: '/research',
    name: 'research',
    component: () => import('@/views/ResearchView.vue'),
    meta: { title: '科研工作台', owner: '域1', proto: 'graph-map.html' }
  },
  {
    path: '/research/export',
    name: 'research-export',
    component: () => import('@/views/ResearchExportView.vue'),
    meta: { title: '数据导出', owner: '域1', proto: 'graph-map.html' }
  },
  // ================= 登录（域2） =================
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/LoginView.vue'),
    meta: { title: '登录 / 注册', owner: '域2', proto: 'login.html' }
  },
  {
    path: '/me',
    name: 'me',
    component: () => import('@/views/MeView.vue'),
    meta: { title: '我的 · 总览', owner: '域2', proto: 'me.html' }
  },
  {
    path: '/me/profile',
    name: 'me-profile',
    component: () => import('@/views/ProfileView.vue'),
    meta: { title: '学习档案', owner: '域2', proto: 'profile.html' }
  },
  {
    path: '/train',
    name: 'train',
    component: () => import('@/views/TrainView.vue'),
    meta: { title: '练习台', owner: '域2', proto: 'train.html' }
  },
  {
    path: '/train/session/:sessionId',
    name: 'train-session',
    component: () => import('@/views/AnswerView.vue'),
    meta: { title: '答题', owner: '域2', proto: 'answer.html' }
  },
  {
    path: '/train/report/:answerId',
    name: 'train-report',
    component: () => import('@/views/ReportView.vue'),
    meta: { title: '评分报告', owner: '域2', proto: 'report.html' }
  },
  {
    path: '/daily',
    name: 'daily',
    component: () => import('@/views/DailyView.vue'),
    meta: { title: '每日一方', owner: '域1', proto: 'formula.html' }
  },
  {
    path: '/me/favorites',
    name: 'me-favorites',
    component: () => import('@/views/FavoritesView.vue'),
    meta: { title: '收藏夹', owner: '域2', proto: 'favorites.html' }
  },
  {
    path: '/me/notes',
    name: 'me-notes',
    component: () => import('@/views/NotesView.vue'),
    meta: { title: '我的笔记', owner: '域2', proto: 'favorites.html' }
  },
  {
    path: '/me/wrong',
    name: 'me-wrong',
    component: () => import('@/views/WrongBookView.vue'),
    meta: { title: '错题本', owner: '域2', proto: 'profile.html' }
  },
  {
    path: '/me/collection',
    name: 'me-collection',
    component: () => import('@/views/CollectionView.vue'),
    meta: { title: '我的方证库', owner: '域2', proto: 'favorites.html' }
  },
  {
    path: '/me/path',
    name: 'me-path',
    component: () => import('@/views/LearningPathView.vue'),
    meta: { title: '学习路径', owner: '域2', proto: 'profile.html' }
  },
  {
    path: '/discuss',
    name: 'discuss',
    component: () => import('@/views/DiscussView.vue'),
    meta: { title: '讨论区', owner: '域2', proto: 'case.html' }
  },
  // ---- 域3 智能域（问）：8 页已实现，视觉照 graph / graph-map / ask / admin 四个原型 ----
  {
    path: '/graph',
    name: 'graph',
    component: () => import('@/views/GraphView.vue'),
    meta: { title: '图谱探索', owner: '域3', proto: 'graph.html' }
  },
  {
    path: '/graph/formula/:id',
    name: 'graph-formula',
    component: () => import('@/views/GraphFormulaView.vue'),
    meta: { title: '方心子图', owner: '域3', proto: 'graph.html' }
  },
  {
    path: '/graph/map',
    name: 'graph-map',
    component: () => import('@/views/GraphMapView.vue'),
    meta: { title: '相似度地图', owner: '域3', proto: 'graph-map.html' }
  },
  {
    path: '/ask',
    name: 'ask',
    component: () => import('@/views/AskView.vue'),
    meta: { title: '智能问答', owner: '域3', proto: 'ask.html' }
  },
  {
    path: '/ask/history',
    name: 'ask-history',
    component: () => import('@/views/AskHistoryView.vue'),
    meta: { title: '会话历史', owner: '域3', proto: 'ask.html' }
  },
  {
    path: '/admin',
    name: 'admin',
    component: () => import('@/views/AdminView.vue'),
    meta: { title: '治理后台', owner: '域3', proto: 'admin.html' }
  },
  {
    path: '/admin/review',
    name: 'admin-review',
    component: () => import('@/views/AdminReviewView.vue'),
    meta: { title: '复核工单', owner: '域3', proto: 'admin.html' }
  },
  {
    path: '/admin/issues',
    name: 'admin-issues',
    component: () => import('@/views/AdminIssuesView.vue'),
    meta: { title: 'OCR 疑点', owner: '域3', proto: 'admin.html' }
  },
  // ---- 待实现（占位，含负责人与原型指引）----
  ...PAGES.map<RouteRecordRaw>((p) => ({
    path: p.path,
    component: () => import('@/views/ComingSoonView.vue'),
    meta: { title: p.title, owner: p.owner, proto: p.proto, soon: true }
  })),
  {
    path: '/v3',
    name: 'v3-shelf',
    component: () => import('@/views/v3/ShelfView.vue'),
    meta: { title: '书库', owner: '域1' }
  },
  {
    path: '/v3/read/:bookId',
    name: 'v3-read',
    component: () => import('@/views/v3/ReaderView.vue'),
    meta: { title: '阅读', owner: '域1' }
  },
  {
    path: '/v3/search',
    component: () => import('@/views/v3/SearchView.vue'),
    meta: { title: '检索', owner: '域1' }
  },
  {
    path: '/v3/formula/:id',
    component: () => import('@/views/v3/FormulaView.vue'),
    meta: { title: '方剂', owner: '域1' }
  },
  {
    path: '/v3/case/:id',
    component: () => import('@/views/v3/CaseView.vue'),
    meta: { title: '医案', owner: '域1' }
  },
  {
    path: '/v3/unit/:id',
    component: () => import('@/views/v3/UnitView.vue'),
    meta: { title: '原文单元', owner: '域1' }
  },
  {
    path: '/v3/practice',
    component: () => import('@/views/v3/PracticeView.vue'),
    meta: { title: '练习', owner: '域1' }
  },
  {
    path: '/v3/review',
    component: () => import('@/views/v3/ReviewView.vue'),
    meta: { title: '复习', owner: '域1' }
  },
  {
    path: '/v3/wrong',
    component: () => import('@/views/v3/WrongView.vue'),
    meta: { title: '错题本', owner: '域1' }
  },
  {
    path: '/v3/me',
    component: () => import('@/views/v3/MeView.vue'),
    meta: { title: '我的', owner: '域1' }
  },
  {
    path: '/v3/ask',
    component: () => import('@/views/v3/AskView.vue'),
    meta: { title: '提问', owner: '域1' }
  },
  { path: '/:pathMatch(.*)*', redirect: '/' }
]

const router = createRouter({ history: createWebHistory(), routes })

// 课程演示：首页属于「某一本书」，没选书就直接回书库
router.beforeEach((to) => {
  if (to.path === '/login') return true
  // 书库与 v3 页面走新后端，需要有效 token：存在但已过期视同没有，免得先渲染一屏空数据再报 2001
  if ((to.path === '/' || to.path === '/home' || to.path.startsWith('/v3')) && !hasUsableToken()) {
    return { path: '/login' }
  }
  return true
})

function hasUsableToken(): boolean {
  const token = getToken()
  return !!token && !isTokenExpired(token)
}

/* ---------- 顶部细进度条：路由切换时先冲 76%，落地补满再淡出 ----------
   App.vue 里的 #progress 之前声明了样式却没人驱动，这里补上，
   点击链接后 100ms 内就有反馈，页面慢的时候不会以为没点上。 */
let hideTimer: number | undefined

function startProgress() {
  const el = document.getElementById('progress')
  if (!el) return
  window.clearTimeout(hideTimer)
  el.classList.add('on')
  el.style.width = '8%'
  requestAnimationFrame(() => {
    el.style.width = '76%'
  })
}

function endProgress() {
  const el = document.getElementById('progress')
  if (!el) return
  el.style.width = '100%'
  window.clearTimeout(hideTimer)
  hideTimer = window.setTimeout(() => {
    el.classList.remove('on')
    window.setTimeout(() => {
      el.style.width = '0'
    }, 260)
  }, 180)
}

router.beforeEach(startProgress)

router.afterEach((to) => {
  const bookTitle = localStorage.getItem('bookTitle')
  document.title = to.path === '/home' && bookTitle ? `${bookTitle} · HerbMind` : 'HerbMind 本草心智'
  document.body.classList.add('loaded')
  mountPageSeals()
  endProgress()
})

router.onError(endProgress)

export default router
