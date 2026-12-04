<template>
  <div class="v3-shelf">
    <header class="head">
      <div>
        <p class="kicker">BACKEND3 · 新版接口</p>
        <h1 class="serif">书库</h1>
        <p class="muted">数据来自 <code>/api/app/books</code>，只返回已入库书目。</p>
      </div>
      <RouterLink class="btn ghost sm" to="/v3/search">去检索</RouterLink>
    </header>

    <div v-if="loading" class="muted">加载中…</div>
    <div v-else-if="error" class="err">{{ error }}</div>

    <div v-else class="grid">
      <RouterLink v-for="b in list" :key="b.bookId" class="card link book" :to="`/v3/read/${b.bookId}`">
        <div class="bn">{{ b.name }}</div>
        <div class="bm">
          {{ b.author }}<template v-if="b.dynasty"> · {{ b.dynasty }}</template>
          <template v-if="b.edition"> · {{ b.edition }}</template>
        </div>
        <span class="go">阅读 →</span>
      </RouterLink>
    </div>

    <p class="muted small">
      <RouterLink to="/">← 回到旧版书库</RouterLink>
    </p>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { books, type Book } from '@/api/v3/app'

const list = ref<Book[]>([])
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    list.value = await books()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.v3-shelf {
  max-width: 1080px;
  margin: 0 auto;
  padding: 40px 24px 80px;
}
.head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 24px;
}
.kicker {
  font-size: 11px;
  letter-spacing: 0.22em;
  color: var(--text-3);
  margin-bottom: 10px;
}
h1 {
  font-size: 32px;
}
.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 16px;
}
.book {
  display: block;
  padding: 22px !important;
}
.book:hover {
  transform: translateY(-2px);
}
.bn {
  font-family: "Noto Serif SC", serif;
  font-size: 22px;
  font-weight: 700;
}
.bm {
  margin-top: 6px;
  font-size: 12.5px;
  color: var(--text-3);
}
.go {
  display: inline-block;
  margin-top: 14px;
  font-size: 13px;
  color: var(--primary-deep);
}
.err {
  color: var(--error);
  padding: 20px 0;
}
.small {
  margin-top: 26px;
  font-size: 12.5px;
}
</style>
