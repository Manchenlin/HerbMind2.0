<template>
  <div class="v3-case">
    <RouterLink class="btn ghost sm" to="/v3">← 书库</RouterLink>
    <div v-if="loading" class="muted">加载中…</div>
    <div v-else-if="error" class="err">{{ error }}</div>
    <template v-else-if="c">
      <h1 class="serif">医案</h1>
      <p class="muted src">
        {{ c.source.bookTitle }} · {{ c.source.chapterTitle }}
        <template v-if="c.source.clauseNo"> · 第 {{ c.source.clauseNo }} 条</template>
      </p>
      <blockquote class="text">{{ c.displayText }}</blockquote>

      <h2 class="sec">涉及方剂</h2>
      <div class="rows">
        <RouterLink v-for="f in c.formulas" :key="f.formulaId" class="row" :to="`/v3/formula/${f.formulaId}`">
          <b>{{ f.name }}</b>
          <span class="muted">{{ f.citations?.length || 0 }} 条原文</span>
          <span class="arrow">→</span>
        </RouterLink>
      </div>
      <p v-if="!c.formulas.length" class="muted">未关联方剂。</p>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { caseDetail, type CaseDetail } from '@/api/v3/app'

const route = useRoute()
const c = ref<CaseDetail | null>(null)
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    c.value = await caseDetail(String(route.params.id))
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.v3-case {
  max-width: 800px;
  margin: 0 auto;
  padding: 32px 24px 80px;
}
h1 {
  font-size: 28px;
  margin: 18px 0 6px;
}
.src {
  font-size: 12.5px;
  margin-bottom: 18px;
}
.text {
  font-family: "Noto Serif SC", serif;
  font-size: 16.5px;
  line-height: 2.1;
  border-left: 2px solid var(--primary);
  padding-left: 18px;
}
.sec {
  font-size: 16px;
  margin: 28px 0 10px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border);
}
.row {
  display: flex;
  gap: 12px;
  align-items: baseline;
  padding: 12px 0;
  border-bottom: 1px solid var(--border);
}
.arrow {
  margin-left: auto;
  color: var(--text-3);
}
.err {
  color: var(--error);
}
</style>
