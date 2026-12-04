<template>
  <div class="v3-formula">
    <RouterLink class="btn ghost sm" to="/v3">← 书库</RouterLink>
    <div v-if="loading" class="muted">加载中…</div>
    <div v-else-if="error" class="err">{{ error }}</div>
    <template v-else-if="f">
      <h1 class="serif">{{ f.name }}</h1>
      <p class="muted src">《{{ f.bookTitle }}》</p>

      <section>
        <h2 class="sec">组成</h2>
        <ul class="comp">
          <li v-for="h in f.composition" :key="h.herbId">
            <span class="herb">{{ h.name }}</span>
            <span class="dose">{{ h.dosageText || '—' }}</span>
          </li>
        </ul>
        <p v-if="!f.composition.length" class="muted">暂无组成数据。</p>
      </section>

      <section v-if="f.citations.length">
        <h2 class="sec">原文</h2>
        <blockquote v-for="c in f.citations" :key="c.unitId" class="cite">
          {{ c.displayText }}
          <footer class="muted">
            {{ c.source.bookTitle }} · {{ c.source.chapterTitle }}
            <template v-if="c.source.clauseNo"> · 第 {{ c.source.clauseNo }} 条</template>
          </footer>
        </blockquote>
      </section>

      <section v-if="f.otherBooks.length">
        <h2 class="sec">其它书的同名方</h2>
        <div v-for="o in f.otherBooks" :key="o.formulaId" class="other">
          <b>{{ o.name }}</b>
          <span class="muted">《{{ o.bookTitle }}》 · {{ o.composition.length }} 味药</span>
          <RouterLink class="link" :to="`/v3/formula/${o.formulaId}`">查看 →</RouterLink>
        </div>
      </section>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { formula, type FormulaDetail } from '@/api/v3/app'

const route = useRoute()
const f = ref<FormulaDetail | null>(null)
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    f.value = await formula(String(route.params.id))
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.v3-formula {
  max-width: 860px;
  margin: 0 auto;
  padding: 32px 24px 80px;
}
h1 {
  font-size: 34px;
  margin: 18px 0 6px;
}
.src {
  font-size: 12.5px;
}
.sec {
  font-size: 16px;
  margin: 28px 0 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border);
}
.comp {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 22px;
  list-style: none;
  padding: 0;
}
.comp li {
  font-family: "Noto Serif SC", serif;
  font-size: 16px;
}
.dose {
  font-size: 12px;
  color: var(--text-3);
  margin-left: 6px;
}
.cite {
  border-left: 2px solid var(--primary);
  padding: 4px 0 4px 16px;
  margin: 0 0 16px;
  font-family: "Noto Serif SC", serif;
  font-size: 15.5px;
  line-height: 2;
}
.cite footer {
  margin-top: 6px;
  font-family: system-ui, sans-serif;
  font-size: 12px;
}
.other {
  display: flex;
  gap: 12px;
  align-items: baseline;
  padding: 12px 0;
  border-bottom: 1px solid var(--border);
  font-size: 14px;
}
.other .link {
  margin-left: auto;
}
.err {
  color: var(--error);
}
</style>
