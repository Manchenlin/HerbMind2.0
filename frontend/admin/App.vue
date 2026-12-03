<template>
  <!-- 未登录：整屏登录页 -->
  <Login v-if="!authed" @done="onLoggedIn" />

  <!-- 已登录：侧栏 + 主区 -->
  <div v-else class="shell">
    <aside class="side">
      <div class="side-brand">
        <div class="mark">H</div>
        <div>
          <div class="t">HerbMind 管理端</div>
          <div class="s">内容治理 · 导入 · 审计</div>
        </div>
      </div>

      <nav class="side-nav">
        <div v-for="g in NAV" :key="g.title" class="nav-group">
          <div class="gh">{{ g.title }}</div>
          <button
            v-for="it in g.items"
            :key="it.path"
            class="nav-item"
            :class="{ on: isActive(it.path) }"
            type="button"
            @click="go(it.path)"
          >
            <span class="ic">{{ it.icon }}</span>
            <span>{{ it.label }}</span>
            <span v-if="it.badge && pendingCount > 0" class="tag">{{ pendingCount }}</span>
          </button>
        </div>
      </nav>

      <div class="side-foot">
        <div class="who">
          <div class="av">{{ (user?.account || 'A').slice(0, 1).toUpperCase() }}</div>
          <div>
            <div class="n">{{ user?.account || '—' }}</div>
            <div class="r">{{ user?.role || '管理员' }}</div>
          </div>
        </div>
        <div class="exp">登录令牌剩余 {{ remain }}</div>
        <button class="nav-item" type="button" style="padding: 7px 8px" @click="doLogout">
          <span class="ic">⎋</span><span>退出登录</span>
        </button>
      </div>
    </aside>

    <div class="main">
      <header class="topbar">
        <h1>{{ currentTitle }}</h1>
        <span class="crumb">{{ API_BASE }}/admin{{ crumbSuffix }}</span>
        <span class="spacer"></span>
        <span class="badge line" :title="user?.expiresAt || ''">令牌剩余 {{ remain }}</span>
        <button class="btn sm" type="button" @click="reloadKey++">刷新</button>
      </header>

      <main class="content">
        <!-- reloadKey 变化时整块重挂，用于"刷新"与登出后清空状态；
             query 也进 key：#/task/x?tab=report 这种外链才能让视图拿到初始 tab -->
        <component
          :is="currentView"
          :key="`${route.path}:${route.id || ''}:${route.query?.toString() || ''}:${reloadKey}`"
        />
      </main>
    </div>
  </div>

  <div class="toasts">
    <div v-for="t in toasts" :key="t.id" class="toast" :class="t.kind">{{ t.text }}</div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import Login from './views/Login.vue'
import Dashboard from './views/Dashboard.vue'
import Applications from './views/Applications.vue'
import Books from './views/Books.vue'
import ImportCreate from './views/ImportCreate.vue'
import TaskLookup from './views/TaskLookup.vue'
import TaskDetail from './views/TaskDetail.vue'
import Gaps from './views/Gaps.vue'
import Conflicts from './views/Conflicts.vue'
import Audit from './views/Audit.vue'
import { API_BASE, clearSession, getToken, getUser, sessionExpired } from './api/client'
import { listApplications } from './api/admin'
import { fmtRemain } from './lib/format'
import { toast, toastErr, toasts } from './lib/toast'

/* ─────────── 路由（hash，够用且不引 vue-router） ─────────── */

interface Route {
  path: string
  id?: string
  /** #/task/xxx?tab=review 里的查询串，视图自己取 */
  query?: URLSearchParams
}

function parseHash(): Route {
  const raw = location.hash.replace(/^#/, '') || '/'
  const [pathPart, qs] = raw.split('?')
  const seg = pathPart.split('/').filter(Boolean)
  const query = new URLSearchParams(qs || '')
  if (seg[0] === 'task' && seg[1]) {
    return { path: '/task', id: decodeURIComponent(seg[1]), query }
  }
  return { path: '/' + (seg[0] || ''), query }
}

const route = ref<Route>(parseHash())
const reloadKey = ref(0)

function onHashChange() {
  route.value = parseHash()
}

function go(path: string) {
  if (location.hash === `#${path}`) return
  location.hash = path
}

/* ─────────── 登录态 ─────────── */

const authed = ref(false)
const user = ref(getUser())
const pendingCount = ref(0)
const remain = ref('—')

function checkAuth() {
  authed.value = !!getToken() && !sessionExpired()
  user.value = getUser()
  remain.value = fmtRemain(user.value?.expiresAt)
  if (!authed.value && getToken() && sessionExpired()) {
    clearSession()
    toast('登录已过期，请重新登录', 'err')
  }
}

function onLoggedIn() {
  checkAuth()
  route.value = { path: '/' }
  location.hash = '/'
  void loadBadge()
}

function doLogout() {
  clearSession()
  authed.value = false
  toast('已退出登录')
}

let timer = 0

onMounted(() => {
  checkAuth()
  window.addEventListener('hashchange', onHashChange)
  window.addEventListener('hm-admin-unauthorized', onUnauthorized)
  timer = window.setInterval(() => {
    checkAuth()
  }, 30_000)
  void loadBadge()
})

onBeforeUnmount(() => {
  window.removeEventListener('hashchange', onHashChange)
  window.removeEventListener('hm-admin-unauthorized', onUnauthorized)
  window.clearInterval(timer)
})

function onUnauthorized() {
  authed.value = false
  toastErr('登录已失效，请重新登录')
}

/** 侧栏「申请审核」上的待审角标：只统计 checkStatus=通过 的可见申请 */
async function loadBadge() {
  if (!getToken()) return
  try {
    const list = await listApplications('待审')
    pendingCount.value = list.length
  } catch {
    pendingCount.value = 0
  }
}

/* ─────────── 导航表 ─────────── */

const NAV = [
  { title: '概览', items: [{ path: '/', label: '工作台', icon: '◧' }] },
  {
    title: '书目',
    items: [
      { path: '/applications', label: '申请审核', icon: '✓', badge: true },
      { path: '/books', label: '书目列表', icon: '▤' }
    ]
  },
  {
    title: '内容导入',
    items: [
      { path: '/import', label: '上传底本', icon: '↑' },
      { path: '/task', label: '导入任务', icon: '⌕' }
    ]
  },
  {
    title: '治理',
    items: [
      { path: '/gaps', label: '内容缺口', icon: '◌' },
      { path: '/conflicts', label: '冲突处置', icon: '⇄' }
    ]
  },
  { title: '审计', items: [{ path: '/audit', label: '审计日志', icon: '☰' }] }
]

const TITLES: Record<string, string> = {
  '/': '工作台',
  '/applications': '书目申请审核',
  '/books': '书目列表',
  '/import': '上传底本并导入',
  '/task': '导入任务',
  '/gaps': '内容缺口',
  '/conflicts': '冲突处置',
  '/audit': '审计日志'
}

const CRUMBS: Record<string, string> = {
  '/': '',
  '/applications': '/book-applications',
  '/books': '/books',
  '/import': '/import-tasks',
  '/task': '/import-tasks/{id}',
  '/gaps': '/gaps',
  '/conflicts': '/conflicts',
  '/audit': '/audit-logs'
}

const VIEWS: Record<string, unknown> = {
  '/': Dashboard,
  '/applications': Applications,
  '/books': Books,
  '/import': ImportCreate,
  '/task': TaskLookup,
  '/gaps': Gaps,
  '/conflicts': Conflicts,
  '/audit': Audit
}

const currentView = computed(() => {
  if (route.value.id && route.value.path === '/task') return TaskDetail
  return VIEWS[route.value.path] || Dashboard
})

const currentTitle = computed(() => {
  if (route.value.id && route.value.path === '/task') return '导入任务详情'
  return TITLES[route.value.path] || '工作台'
})

const crumbSuffix = computed(() => {
  if (route.value.id && route.value.path === '/task') return `/import-tasks/${route.value.id}`
  return CRUMBS[route.value.path] ?? ''
})

function isActive(path: string): boolean {
  if (path === '/') return route.value.path === '/'
  // /task/:id 也算「导入任务」高亮
  return route.value.path === path
}
</script>
