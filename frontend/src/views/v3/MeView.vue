<template>
  <div class="page narrow">
    <div class="page-head">
      <span class="ph-bar"></span>
      <div>
        <h1>我的</h1>
        <p class="muted">账号、复习概览与学习记录。</p>
      </div>
    </div>

    <div class="grid cols-2">
      <div class="card">
        <h2>账号</h2>
        <p v-if="who" style="margin-top:10px"><b>{{ who.account }}</b> <span class="chip" style="margin-left:8px">{{ who.role }}</span></p>
        <p class="muted small" style="margin-top:6px">ID：{{ who?.userId }}</p>
      </div>
      <div class="card">
        <h2>复习概览</h2>
        <p style="margin-top:10px">
          <b style="font-size:26px">{{ summary?.dueCount ?? '—' }}</b> <span class="muted small">今日到期</span>
          <b style="font-size:26px;margin-left:18px">{{ summary?.streakDays ?? '—' }}</b> <span class="muted small">连续天数</span>
        </p>
        <RouterLink class="btn ghost sm" to="/v3/review" style="margin-top:10px">去复习</RouterLink>
      </div>
    </div>

    <div class="card" style="margin-top:16px">
      <h2>学习记录</h2>
      <p class="muted small" style="margin-top:6px">清空会删除我的复习条目、作答、收藏、笔记和阅读进度，账号保留。</p>
      <button class="btn ghost sm" style="margin-top:10px;color:var(--error)" @click="clearAll">清空我的学习记录</button>
      <p v-if="msg" class="small" style="margin-top:10px">{{ msg }}</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { clearRecords, me, reviewsSummary, type UserView } from '@/api/v3/app'

const who = ref<UserView | null>(null)
const summary = ref<{ dueCount: number; streakDays: number } | null>(null)
const msg = ref('')

async function clearAll() {
  if (!confirm('确定清空所有学习记录？')) return
  try {
    const r = await clearRecords()
    msg.value = '已清空：' + Object.entries(r.deleted).map(([k, v]) => `${k} ${v}`).join('，')
  } catch (e) { msg.value = e instanceof Error ? e.message : '清空失败' }
}

onMounted(async () => {
  try { who.value = await me() } catch { /* 忽略 */ }
  try { summary.value = await reviewsSummary() } catch { /* 忽略 */ }
})
</script>

<style scoped>
.grid.cols-2 { grid-template-columns: repeat(2, minmax(0,1fr)); }
@media (max-width: 900px) { .grid.cols-2 { grid-template-columns: 1fr; } }
</style>
