<template>
  <div id="progress"></div>

  <!-- 页面切换统一走顶部面包屑：以首页为根，点哪级回哪级。
       书库、阅读页、检索等都不再各自放返回按钮，避免同一件事有好几个入口。 -->
  <header v-if="crumbs.length" class="crumbsbar">
    <nav class="crumbs" aria-label="当前位置">
      <template v-for="(c, i) in crumbs" :key="c.to + c.label">
        <RouterLink v-if="c.clickable" class="crumb" :to="c.to">{{ c.label }}</RouterLink>
        <span v-else class="crumb cur" aria-current="page">{{ c.label }}</span>
        <span v-if="i < crumbs.length - 1" class="crumb-sep" aria-hidden="true">/</span>
      </template>
    </nav>
  </header>

  <main :class="{ subpage: !bare }">
    <RouterView />
  </main>

  <ServiceStatus />
</template>

<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import ServiceStatus from '@/components/ServiceStatus.vue'
import { readingTitle } from '@/lib/readingTitle'

const route = useRoute()

/** 整屏页面自己铺满视口，不套 .subpage（否则会多出一层最大宽度与内边距） */
const bare = computed(
  () =>
    route.path === '/home' ||
    route.path === '/v3' ||
    route.path.startsWith('/v3/read')
)

interface Crumb {
  label: string
  to: string
  clickable: boolean
}

/** 栏目下的页面：值即面包屑二级文字 */
const PAGE_LABEL: Record<string, string> = {
  '/v3/search': '检索',
  '/v3/practice': '练习',
  '/v3/review': '复习',
  '/v3/wrong': '错题本',
  '/v3/me': '我的',
  '/v3/ask': '提问',
  '/apply': '申请书目'
}

function labelOf(path: string): string {
  if (path.startsWith('/v3/read/')) return readingTitle.value || '阅读原文'
  if (path.startsWith('/v3/formula/')) return '方剂'
  if (path.startsWith('/v3/case/')) return '医案'
  if (path.startsWith('/v3/unit/')) return '原文单元'
  return PAGE_LABEL[path] || (route.meta.title as string) || '当前页'
}

/**
 * 真正挂在「书库」下面、要从书里点进去的页面。
 * 注意别按 `/v3/` 前缀一刀切：检索、练习、复习、错题本、我的、提问都是与书库并列的一级入口，
 * 把它们当成书库的子页，面包屑就成了「首页 / 书库 / 检索」，多出一层不存在的层级。
 */
const BOOK_SCOPED = ['/v3/read/', '/v3/formula/', '/v3/case/', '/v3/unit/']

/**
 * 面包屑：一级固定「首页」，书库链路上再挂「书库」，最后是当前页。
 * 阅读页的当前级（书名）也可点：点了回到同一位置，只当刷新，不会把人弹回第一节。
 */
const crumbs = computed<Crumb[]>(() => {
  const path = route.path
  if (path === '/login') return []

  if (path === '/home') return [{ label: '首页', to: '/home', clickable: false }]

  const list: Crumb[] = [{ label: '首页', to: '/home', clickable: true }]
  if (path === '/v3') {
    list.push({ label: '书库', to: '/v3', clickable: false })
    return list
  }
  if (BOOK_SCOPED.some((prefix) => path.startsWith(prefix))) {
    list.push({ label: '书库', to: '/v3', clickable: true })
    list.push({
      label: labelOf(path),
      // route.path 不含查询串：阅读页点书名等于回到"该书上次位置"，只当刷新
      to: path,
      clickable: path.startsWith('/v3/read/')
    })
    return list
  }
  list.push({ label: labelOf(path), to: path, clickable: false })
  return list
})

onMounted(() => document.body.classList.add('loaded'))
</script>

<style>
/* 顶部面包屑：独占一行、贴最顶端，窄屏也全显示，只做横向滚动 */
.crumbsbar {
  position: sticky;
  top: 0;
  z-index: 90;
  padding: 9px clamp(14px, 4vw, 40px);
  background: rgba(255, 255, 255, 0.55);
  -webkit-backdrop-filter: var(--glass-blur);
  backdrop-filter: var(--glass-blur);
  border-bottom: 1px solid rgba(255, 255, 255, 0.55);
}
.crumbs {
  display: flex;
  align-items: center;
  gap: 8px;
  white-space: nowrap;
  overflow-x: auto;
  scrollbar-width: none;
  font-size: 13px;
  line-height: 1.5;
}
.crumbs::-webkit-scrollbar {
  display: none;
}
.crumb {
  color: #4a6a94;
  text-decoration: none;
  font-weight: 600;
  padding: 2px 0;
}
a.crumb:hover {
  color: #1f63f2;
}
.crumb.cur {
  color: #17418f;
  font-weight: 700;
  cursor: default;
}
.crumb-sep {
  color: #b6c6de;
  font-size: 12px;
}
</style>
