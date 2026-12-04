<template>
  <div class="v3-reader">
    <header class="head">
      <RouterLink class="btn ghost sm" to="/v3">← 书库</RouterLink>
      <span class="muted">{{ bookName }}</span>
      <RouterLink class="btn ghost sm" :to="`/v3/search?bookId=${bookId}`">检索本书</RouterLink>
    </header>

    <div v-if="error" class="err">{{ error }}</div>

    <div v-else class="layout">
      <aside class="toc card">
        <div v-if="chLoading" class="muted">目录加载中…</div>
        <template v-else>
          <button
            v-for="c in flat"
            :key="c.id"
            class="node"
            :class="[`lv${c.level}`, { on: c.id === chapterId }]"
            @click="select(c.id)"
          >{{ c.name }}</button>
        </template>
      </aside>

      <section class="body">
        <div class="crumb muted">
          {{ bookName }}<template v-if="current"> / {{ current.name }}</template>
        </div>

        <div v-if="unitsLoading" class="muted">正文加载中…</div>
        <div v-else-if="!page.list.length" class="muted">本节暂无正文。</div>

        <template v-else>
          <article v-for="u in page.list" :id="`u-${u.id}`" :key="u.id" class="unit">
            <div class="uhead">
              <span v-if="u.clauseNo" class="no">第 {{ u.clauseNo }} 条</span>
              <span v-if="u.sourceNature" class="chip">{{ u.sourceNature }}</span>
              <span class="muted seq">#{{ u.seq }}</span>
            </div>
            <p class="text">{{ u.displayText }}</p>
            <div class="meta">
              <span class="muted">{{ u.source.bookTitle }} · {{ u.source.chapterTitle }}</span>
              <span v-for="m in u.mentions" :key="m.formulaId" class="chip clickable" @click="goFormula(m.formulaId)">
                {{ m.name }}<template v-if="m.isPrimary">（主方）</template>
              </span>
            </div>
          </article>

          <div class="pager">
            <button class="btn ghost sm" :disabled="page.page <= 1" @click="loadUnits(page.page - 1)">上一页</button>
            <span class="muted">{{ page.page }} / {{ Math.max(1, Math.ceil(page.total / page.size)) }} · 共 {{ page.total }} 段</span>
            <button class="btn ghost sm" :disabled="page.page >= Math.ceil(page.total / page.size)" @click="loadUnits(page.page + 1)">下一页</button>
          </div>
        </template>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { books, chapters, saveProgress, units, type Chapter, type Page, type Unit } from '@/api/v3/app'

const route = useRoute()
const router = useRouter()
const bookId = computed(() => String(route.params.bookId))
const chapterId = ref(String(route.query.chapterId || ''))

const tree = ref<Chapter[]>([])
const flat = ref<Array<Chapter & { level: number }>>([])
const chLoading = ref(true)
const current = computed(() => flat.value.find((c) => c.id === chapterId.value))

const page = ref<Page<Unit>>({ list: [], total: 0, page: 1, size: 40 })
const unitsLoading = ref(false)
const error = ref('')
const bookName = ref('')

function flatten(list: Chapter[], level = 1, out: Array<Chapter & { level: number }> = []) {
  for (const c of list) {
    out.push({ ...c, level })
    if (c.children?.length) flatten(c.children, level + 1, out)
  }
  return out
}

function firstLeaf(list: Chapter[]): string {
  const f = flatten(list)
  const leaf = f.find((c) => !c.children?.length)
  return leaf?.id || f[0]?.id || ''
}

async function loadUnits(p = 1) {
  if (!chapterId.value) return
  unitsLoading.value = true
  try {
    page.value = await units(chapterId.value, p, 40)
    router.replace({ query: { ...route.query, chapterId: chapterId.value } })
    scheduleSave(page.value.list[0]?.id || '')
    await nextTick()
    scrollToAnchor()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '正文加载失败'
  } finally {
    unitsLoading.value = false
  }
}

/* 阅读进度：切章或翻页后 2 秒写一次，离开页面立即补写（FR-203、FR-702） */
let saveTimer: number | undefined
let pendingUnitId = ''

function scheduleSave(unitId: string) {
  if (!unitId || !bookId.value || !chapterId.value) return
  pendingUnitId = unitId
  window.clearTimeout(saveTimer)
  saveTimer = window.setTimeout(flushSave, 2000)
}

function flushSave() {
  window.clearTimeout(saveTimer)
  const unitId = pendingUnitId
  pendingUnitId = ''
  if (unitId) saveProgress(bookId.value, chapterId.value, unitId).catch(() => {})
}

/** 从首页「继续阅读」进来时定位到上次那一段；不在本页则忽略 */
function scrollToAnchor() {
  const id = String(route.query.unitId || '')
  if (id) document.getElementById(`u-${id}`)?.scrollIntoView({ block: 'center' })
}

onBeforeUnmount(flushSave)

function select(id: string) {
  if (id === chapterId.value) return
  chapterId.value = id
  loadUnits(1)
}

function goFormula(id: string) {
  router.push(`/v3/formula/${id}`)
}

async function load() {
  chLoading.value = true
  error.value = ''
  try {
    const all = await books()
    bookName.value = all.find((b) => b.bookId === bookId.value)?.name || ''
    tree.value = await chapters(bookId.value)
    flat.value = flatten(tree.value)
    if (!chapterId.value || !flat.value.some((c) => c.id === chapterId.value)) {
      chapterId.value = firstLeaf(tree.value)
    }
    await loadUnits(1)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '目录加载失败'
  } finally {
    chLoading.value = false
  }
}

watch(bookId, load)
onMounted(load)
</script>

<style scoped>
.v3-reader {
  max-width: 1180px;
  margin: 0 auto;
  padding: 28px 24px 80px;
}
.head {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 18px;
}
.layout {
  display: grid;
  grid-template-columns: 250px minmax(0, 1fr);
  gap: 22px;
  align-items: start;
}
.toc {
  padding: 14px !important;
  max-height: 72vh;
  overflow: auto;
  position: sticky;
  top: 80px;
}
.node {
  display: block;
  width: 100%;
  text-align: left;
  padding: 6px 8px;
  border: none;
  background: none;
  border-radius: 6px;
  font-size: 13px;
  color: var(--text-2);
  cursor: pointer;
}
.node:hover {
  background: var(--surface-2);
}
.node.on {
  background: var(--primary-soft);
  color: var(--primary-deep);
  font-weight: 600;
}
.node.lv2 { padding-left: 18px; }
.node.lv3 { padding-left: 30px; font-size: 12.5px; }
.body {
  min-width: 0;
}
.crumb {
  font-size: 12.5px;
  margin-bottom: 10px;
}
.unit {
  padding: 16px 0;
  border-bottom: 1px solid var(--border);
}
.uhead {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}
.no {
  font-size: 12px;
  color: var(--primary-deep);
}
.seq {
  margin-left: auto;
  font-size: 11px;
}
.text {
  font-family: "Noto Serif SC", serif;
  font-size: 16px;
  line-height: 2;
}
.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-top: 8px;
  font-size: 12px;
}
.pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 18px;
  font-size: 12.5px;
}
.err {
  color: var(--error);
  padding: 20px 0;
}
</style>
