<template>
  <div id="progress"></div>

  <!-- 首页 / 登录页：整屏门户，不叠返回栏；其余页面统一顶部返回键 -->
  <template v-if="showBack">
    <div class="backbar">
      <RouterLink class="back" :to="backTo">
        <span aria-hidden="true">←</span> {{ backLabel }}
      </RouterLink>
      <span class="brandmini">本草心智</span>
    </div>
    <main class="subpage">
      <RouterView />
    </main>
  </template>

  <main v-else>
    <RouterView />
  </main>

  <ServiceStatus />
</template>

<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import ServiceStatus from '@/components/ServiceStatus.vue'

const route = useRoute()

// 首屏三页（书库 / 主页 / 登录）是整屏布局，不叠返回栏；阅读页自带页头，也不叠
const showBack = computed(
  () =>
    route.path !== '/' &&
    route.path !== '/login' &&
    route.path !== '/home' &&
    route.path !== '/v3' &&
    !route.path.startsWith('/v3/read')
)

/** 详情页没有「列表父级」可言，统一回它所属的一级栏目 */
const DETAIL_PARENT: Record<string, string> = {
  '/home': '/v3',
  '/node': '/library',
  '/formula': '/library',
  '/case': '/cases',
  '/quote': '/search'
}

const backTo = computed(() => {
  const segs = route.path.split('/').filter(Boolean)
  if (segs.length === 0) return '/v3'
  if (segs.length === 1) {
    const top = `/${segs[0]}`
    // 第二界面（/home）下的所有一级页，返回键都回第二界面，而不是书库
    return DETAIL_PARENT[top] ?? '/home'
  }
  // 多级页面回到它的一级栏目：/me/profile → /me、/train/session/1 → /train
  return `/${segs[0]}`
})

const backLabel = computed(() => {
  if (backTo.value === '/home') return '返回主页'
  if (backTo.value === '/v3') return '返回书库'
  return '返回上一级'
})

onMounted(() => document.body.classList.add('loaded'))
</script>
