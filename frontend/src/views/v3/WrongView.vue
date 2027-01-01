<template>
  <div class="page narrow">
    <div class="page-head">
      <span class="ph-bar"></span>
      <div>
        <h1>错题本</h1>
        <p class="muted">每页 20 条，按最近答错时间倒序。</p>
      </div>
      <RouterLink class="btn ghost sm" to="/v3/practice">去练习</RouterLink>
    </div>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="err">{{ error }}</p>
    <div v-else-if="!page.list.length" class="muted">还没有错题。</div>

    <article v-for="w in page.list" :key="w.questionId" class="card item">
      <div class="ihead">
        <span class="tag">{{ w.type }}</span>
        <span class="muted small">答错 {{ w.wrongCount }} 次 · {{ w.lastWrongAt?.slice(0, 10) }}</span>
      </div>
      <p class="stem">{{ w.stem }}</p>
      <p v-if="w.displayText" class="small muted">
        依据：{{ w.displayText.slice(0, 60) }}…
        <RouterLink v-if="w.unitId" :to="`/v3/unit/${w.unitId}`">查看单元</RouterLink>
      </p>
      <p v-else-if="w.bookName" class="small muted">出自《{{ w.bookName }}》（题库题，无原文依据）</p>
    </article>

    <div class="pager">
      <button class="btn ghost sm" :disabled="page.page <= 1" @click="load(page.page - 1)">上一页</button>
      <span class="muted small">{{ page.page }} / {{ Math.max(1, Math.ceil(page.total / page.size)) }} · 共 {{ page.total }} 条</span>
      <button class="btn ghost sm" :disabled="page.page >= Math.ceil(page.total / page.size)" @click="load(page.page + 1)">下一页</button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { wrongAnswers, type Page, type WrongAnswer } from '@/api/v3/app'

const page = ref<Page<WrongAnswer>>({ list: [], total: 0, page: 1, size: 20 })
const loading = ref(true)
const error = ref('')

async function load(p = 1) {
  loading.value = true
  error.value = ''
  try { page.value = await wrongAnswers(p) }
  catch (e) { error.value = e instanceof Error ? e.message : '加载失败' }
  finally { loading.value = false }
}
onMounted(() => load(1))
</script>

<style scoped>
.item { margin-bottom: 12px; }
.ihead { display: flex; gap: 10px; align-items: center; margin-bottom: 8px; }
.stem { font-size: 15px; }
.pager { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-top: 16px; }
</style>
