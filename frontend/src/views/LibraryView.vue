<template>
  <div>
    <div class="page-head">
      <span class="ph-bar"></span>
      <div>
        <h1>典籍浏览</h1>
        <p class="muted">按 章 → 节 → 类 阅读原文；点方名看方剂。</p>
      </div>
      <span class="pill-tabs" v-if="books.length > 1">
        <button
          v-for="b in books"
          :key="b.bookId"
          :class="{ active: b.bookId === bookId }"
          @click="switchBook(b.bookId)"
        >{{ b.name }}</button>
      </span>
    </div>

    <p v-if="error" class="err">{{ error }}</p>

    <div class="lib-layout">
      <aside class="card lib-toc">
        <h3 style="margin-bottom:10px">目录 · <span class="muted" style="font-weight:400;font-size:13px">{{ bookName }}</span></h3>
        <button
          v-for="c in flat"
          :key="c.id"
          class="node-btn"
          :class="[`lvl-${c.level}`, { on: c.id === chapterId }]"
          @click="select(c.id)"
        >{{ c.name }}</button>
      </aside>

      <section class="card">
        <div class="lib-nav">
          <button class="btn ghost sm" :disabled="!prev" @click="prev && select(prev.id)">← 上一节</button>
          <span class="muted" style="font-size:12px">{{ posLabel }}</span>
          <button class="btn ghost sm" :disabled="!next" @click="next && select(next.id)">下一节 →</button>
        </div>

        <div class="crumb">
          {{ bookName }}<template v-if="current"> / {{ current.name }}</template>
        </div>

        <p v-if="unitsLoading" class="muted">正文加载中…</p>
        <p v-else-if="!page.list.length" class="muted">本节暂无正文。</p>

        <template v-else>
          <article v-for="u in page.list" :key="u.id" class="unit">
            <div class="unit-head">
              <RouterLink v-if="u.clauseNo" class="unit-title serif" :to="`/v3/unit/${u.id}`">第 {{ u.clauseNo }} 条 ↗</RouterLink>
              <span v-else class="unit-title serif">原文</span>
              <span v-if="u.sourceNature" class="chip">{{ u.sourceNature }}</span>
              <span class="muted" style="font-size:12px">#{{ u.seq }}</span>
            </div>
            <p class="unit-body serif">{{ u.displayText }}</p>
            <div class="unit-meta">
              <span class="muted" style="font-size:12px">{{ u.source.bookTitle }} · {{ u.source.chapterTitle }}</span>
              <RouterLink
                v-for="m in u.mentions"
                :key="m.formulaId"
                class="chip primary clickable"
                :to="`/v3/formula/${m.formulaId}`"
              >{{ m.name }}</RouterLink>
            </div>
          </article>

          <div class="pager">
            <button class="btn ghost sm" :disabled="page.page <= 1" @click="loadUnits(page.page - 1)">上一页</button>
            <span class="muted" style="font-size:12px">{{ page.page }} / {{ Math.max(1, Math.ceil(page.total / page.size)) }} · 共 {{ page.total }} 段</span>
            <button class="btn ghost sm" :disabled="page.page >= Math.ceil(page.total / page.size)" @click="loadUnits(page.page + 1)">下一页</button>
          </div>
        </template>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { books as listBooks, chapters, units, type Book, type Chapter, type Page, type Unit } from '@/api/v3/app'

const route = useRoute()
const books = ref<Book[]>([])
const bookId = ref(String(route.query.bookId || ''))
const flat = ref<Array<Chapter & { level: number }>>([])
const chapterId = ref('')
const page = ref<Page<Unit>>({ list: [], total: 0, page: 1, size: 40 })
const unitsLoading = ref(false)
const error = ref('')

const bookName = computed(() => books.value.find((b) => b.bookId === bookId.value)?.name || '')
const current = computed(() => flat.value.find((c) => c.id === chapterId.value))
const idx = computed(() => flat.value.findIndex((c) => c.id === chapterId.value))
const prev = computed(() => (idx.value > 0 ? flat.value[idx.value - 1] : null))
const next = computed(() => (idx.value >= 0 && idx.value < flat.value.length - 1 ? flat.value[idx.value + 1] : null))
const posLabel = computed(() => (idx.value >= 0 ? `${idx.value + 1} / ${flat.value.length}` : '—'))

function flatten(list: Chapter[], level = 1, out: Array<Chapter & { level: number }> = []) {
  for (const c of list) {
    out.push({ ...c, level })
    if (c.children?.length) flatten(c.children, level + 1, out)
  }
  return out
}

async function loadUnits(p = 1) {
  if (!chapterId.value) return
  unitsLoading.value = true
  try {
    page.value = await units(chapterId.value, p, 40)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '正文加载失败'
  } finally {
    unitsLoading.value = false
  }
}

function select(id: string) {
  if (id === chapterId.value) return
  chapterId.value = id
  loadUnits(1)
}

async function switchBook(id: string) {
  if (id === bookId.value) return
  bookId.value = id
  await loadTree()
}

async function loadTree() {
  error.value = ''
  try {
    const tree = await chapters(bookId.value)
    flat.value = flatten(tree)
    const firstLeaf = flat.value.find((c) => !c.children?.length) || flat.value[0]
    chapterId.value = firstLeaf?.id || ''
    await loadUnits(1)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '目录加载失败'
  }
}

async function boot() {
  try {
    books.value = await listBooks()
    if (!bookId.value || !books.value.some((b) => b.bookId === bookId.value)) {
      bookId.value = books.value[0]?.bookId || ''
    }
    await loadTree()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  }
}

watch(() => route.query.bookId, (v) => {
  if (v && String(v) !== bookId.value) {
    bookId.value = String(v)
    loadTree()
  }
})

onMounted(boot)
</script>

<style scoped>
.page-head {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 18px;
  flex-wrap: wrap;
}
.page-head h1 {
  font-size: 30px;
}
.lib-layout {
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}
.lib-toc {
  position: sticky;
  top: 84px;
  max-height: 74vh;
  overflow: auto;
}
.node-btn {
  display: block;
  width: 100%;
  text-align: left;
  border: none;
  background: none;
  padding: 6px 9px;
  border-radius: 7px;
  font-size: 13px;
  color: var(--text-2);
  cursor: pointer;
}
.node-btn:hover {
  background: var(--surface-2);
}
.node-btn.on {
  background: var(--primary-soft);
  color: var(--primary-deep);
  font-weight: 600;
}
.lvl-2 { padding-left: 20px; }
.lvl-3 { padding-left: 32px; font-size: 12.5px; }
.lib-nav {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}
.crumb {
  font-size: 12.5px;
  color: var(--text-3);
  margin-bottom: 12px;
}
.unit {
  padding: 14px 0;
  border-bottom: 1px solid var(--border);
}
.unit-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 6px;
}
.unit-title {
  font-size: 15px;
  font-weight: 600;
}
.unit-body {
  font-size: 15.5px;
  line-height: 2;
  white-space: pre-line;
}
.unit-meta {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
  margin-top: 8px;
}
.pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 16px;
}
@media (max-width: 900px) {
  .lib-layout { grid-template-columns: 1fr; }
  .lib-toc { position: static; max-height: 260px; }
}
</style>
