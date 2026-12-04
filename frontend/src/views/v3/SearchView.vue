<template>
  <div class="v3-search">
    <header class="head">
      <RouterLink class="btn ghost sm" to="/v3">← 书库</RouterLink>
      <h1 class="serif">检索</h1>
      <span class="muted small">{{ result?.query ? `「${result.query}」` : '统一检索 /api/app/search' }}</span>
    </header>

    <form class="bar" @submit.prevent="run">
      <input v-model="q" class="input" placeholder="桂枝 / 无汗而喘 / 麻黄汤" />
      <select v-model="scope" class="input sel">
        <option value="all">全部</option>
        <option value="units">原文</option>
        <option value="formulas">方剂</option>
        <option value="cases">医案</option>
      </select>
      <button class="btn primary" type="submit" :disabled="loading">{{ loading ? '检索中…' : '检索' }}</button>
    </form>

    <p v-if="error" class="err">{{ error }}</p>

    <template v-if="result">
      <section v-if="result.groups.units.length">
        <h2 class="sec">原文 <span class="muted">{{ result.groups.units.length }} 条</span></h2>
        <article v-for="u in result.groups.units" :key="u.unitId" class="hit">
          <p class="text">{{ u.displayText }}</p>
          <div class="meta">
            <span class="chip">{{ u.sourceNature || '原文' }}</span>
            <span class="muted">{{ u.source.bookTitle }} · {{ u.source.chapterTitle }}</span>
            <RouterLink class="link" :to="`/v3/unit/${u.unitId}`">查看单元 →</RouterLink>
          </div>
        </article>
      </section>

      <section v-if="result.groups.formulas.length">
        <h2 class="sec">方剂 <span class="muted">{{ result.groups.formulas.length }} 首</span></h2>
        <div class="rows">
          <RouterLink v-for="f in result.groups.formulas" :key="f.formulaId" class="row" :to="`/v3/formula/${f.formulaId}`">
            <b>{{ f.name }}</b>
            <span class="muted">{{ f.source.bookTitle }}</span>
            <span class="arrow">→</span>
          </RouterLink>
        </div>
      </section>

      <section v-if="result.groups.cases.length">
        <h2 class="sec">医案 <span class="muted">{{ result.groups.cases.length }} 则</span></h2>
        <div class="rows">
          <RouterLink v-for="c in result.groups.cases" :key="c.caseId" class="row" :to="`/v3/case/${c.caseId}`">
            <b>{{ c.source.bookTitle }} · 医案</b>
            <span class="muted clip">{{ c.displayText }}</span>
            <span class="arrow">→</span>
          </RouterLink>
        </div>
      </section>

      <p v-if="!result.groups.units.length && !result.groups.formulas.length && !result.groups.cases.length" class="muted">
        没有命中，换个词试试。
      </p>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { search, type Scope, type SearchResult } from '@/api/v3/app'

const route = useRoute()
const q = ref(String(route.query.q || ''))
const scope = ref<Scope>((route.query.scope as Scope) || 'all')
const result = ref<SearchResult | null>(null)
const loading = ref(false)
const error = ref('')

async function run() {
  if (!q.value.trim()) return
  loading.value = true
  error.value = ''
  try {
    result.value = await search(q.value.trim(), scope.value, route.query.bookId ? String(route.query.bookId) : undefined)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '检索失败'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  if (!q.value) q.value = '桂枝'
  run()
})
</script>

<style scoped>
.v3-search {
  max-width: 960px;
  margin: 0 auto;
  padding: 28px 24px 80px;
}
.head {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 16px;
}
h1 {
  font-size: 26px;
}
.small {
  font-size: 12.5px;
}
.bar {
  display: flex;
  gap: 10px;
  margin-bottom: 22px;
}
.bar .input {
  flex: 1;
}
.sel {
  width: 110px;
  flex: none;
}
.sec {
  font-size: 16px;
  margin: 26px 0 10px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border);
}
.sec .muted {
  font-size: 12px;
  font-weight: 400;
  margin-left: 6px;
}
.hit {
  padding: 14px 0;
  border-bottom: 1px solid var(--border);
}
.text {
  font-family: "Noto Serif SC", serif;
  font-size: 15.5px;
  line-height: 1.95;
}
.meta {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  margin-top: 6px;
  font-size: 12px;
}
.rows {
  display: flex;
  flex-direction: column;
}
.row {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--border);
  font-size: 14px;
}
.row:hover {
  background: var(--surface-2);
}
.arrow {
  margin-left: auto;
  color: var(--text-3);
}
.clip {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 60%;
  font-size: 12.5px;
}
.err {
  color: var(--error);
}
</style>
