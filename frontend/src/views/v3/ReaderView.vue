<template>
  <div class="v3-reader" :class="[`theme-${theme}`, `font-${font}`]">
    <header class="head">
      <button class="btn ghost sm only-mobile" type="button" @click="drawer = true">目录</button>
      <span class="book">{{ bookName }}</span>
      <span class="spacer"></span>
      <button class="btn ghost sm" type="button" @click="settingsOpen = !settingsOpen">阅读设置</button>
      <RouterLink class="btn ghost sm" :to="`/v3/search?bookId=${bookId}`">检索本书</RouterLink>
    </header>

    <div v-if="settingsOpen" class="settings">
      <div class="s-row">
        <span class="s-k">字号</span>
        <div class="s-opts">
          <button
            v-for="o in FONTS"
            :key="o.key"
            class="s-opt"
            type="button"
            :class="{ on: font === o.key }"
            @click="setFont(o.key)"
          >{{ o.label }}</button>
        </div>
      </div>
      <div class="s-row">
        <span class="s-k">主题</span>
        <div class="s-opts">
          <button
            v-for="o in THEMES"
            :key="o.key"
            class="s-opt"
            type="button"
            :class="{ on: theme === o.key }"
            @click="setTheme(o.key)"
          >{{ o.label }}</button>
        </div>
      </div>
    </div>

    <div v-if="error" class="err">{{ error }}</div>

    <div v-else class="layout">
      <aside class="toc" :class="{ open: drawer }">
        <div class="toc-h">
          <input v-model="keyword" class="toc-search" type="search" placeholder="目录内搜索" />
          <button class="btn ghost sm only-mobile" type="button" @click="drawer = false">收起</button>
        </div>
        <div v-if="chLoading" class="muted small">目录加载中…</div>
        <div v-else-if="!visible.length" class="muted small">
          {{ keyword ? '没有匹配的章节' : '本书暂无目录' }}
        </div>
        <div v-else class="toc-list">
          <div v-for="c in visible" :key="c.id" class="node-row" :style="{ paddingLeft: indent(c.level) }">
            <button
              v-if="c.hasChildren && !keyword"
              class="twist"
              type="button"
              :aria-label="expanded.has(c.id) ? '收起下级' : '展开下级'"
              @click="toggle(c.id)"
            >{{ expanded.has(c.id) ? '▾' : '▸' }}</button>
            <span v-else class="twist ghost"></span>
            <button class="node" :class="{ on: c.id === activeId }" type="button" @click="select(c.id)">
              {{ c.name }}
            </button>
          </div>
        </div>
      </aside>

      <section ref="bodyEl" class="body">
        <div v-if="loading" class="muted">正文加载中…</div>
        <template v-else-if="chapter">
          <div class="crumb muted">
            {{ bookName }}<template v-if="chapter.level > 1"> / {{ chapter.name }}</template>
            <span v-if="chapter.chapterCount > 1" class="crumb-more">
              · 本章含 {{ chapter.chapterCount }} 个小节、{{ chapter.totalUnits }} 段
            </span>
          </div>

          <article class="sheet">
            <h1 class="ch-title">{{ chapter.name }}</h1>
            <div v-if="!chapter.units.length" class="muted">本节暂无正文。</div>

            <template v-for="(u, i) in chapter.units" :key="u.id">
              <h2
                v-if="showSection(i)"
                class="sec-title"
                :class="`lv${Math.min(u.chapterLevel, 4)}`"
              >{{ u.chapterTitle }}</h2>
              <div :id="`u-${u.id}`" class="unit" :data-unit="u.id">
                <p class="text">
                  <span v-if="u.clauseNo" class="clause">第 {{ u.clauseNo }} 条</span>{{ u.displayText }}
                </p>
                <div v-if="u.mentions.length" class="mentions">
                  <button
                    v-for="m in u.mentions"
                    :key="m.formulaId"
                    class="chip"
                    type="button"
                    @click="goFormula(m.formulaId)"
                  >{{ m.name }}<template v-if="m.isPrimary">（主方）</template></button>
                </div>
              </div>
            </template>

            <div class="tail">
              <button v-if="nextChapter" class="btn ghost sm" type="button" @click="select(nextChapter.id)">
                继续读「{{ nextChapter.name }}」→
              </button>
              <span v-else class="muted small">已读到全书最后。</span>
            </div>
          </article>
        </template>
      </section>
    </div>

    <div v-if="drawer" class="mask only-mobile" @click="drawer = false"></div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { readingTitle } from '@/lib/readingTitle'
import {
  books,
  chapterUnits,
  chapters,
  progressByBooks,
  saveProgress,
  type Chapter,
  type ChapterUnits
} from '@/api/v3/app'

const FONTS = [
  { key: 'sm', label: '小' },
  { key: 'md', label: '中' },
  { key: 'lg', label: '大' }
] as const

const THEMES = [
  { key: 'paper', label: '纸白' },
  { key: 'sepia', label: '米黄' },
  { key: 'night', label: '夜间' }
] as const

type FontKey = (typeof FONTS)[number]['key']
type ThemeKey = (typeof THEMES)[number]['key']

const FONT_STORE = 'herbmind.reader.font'
const THEME_STORE = 'herbmind.reader.theme'

const route = useRoute()
const router = useRouter()
const bookId = computed(() => String(route.params.bookId))
const activeId = ref(String(route.query.chapterId || ''))
/** 本次进入要定位到的那一段，定位一次后清空，避免翻章又跳回去 */
const startUnit = ref(String(route.query.unitId || ''))

/* 顶部面包屑点书名会去掉章段参数：视作"刷新"，按该书上次位置重新定位，
   人还停在原地，不会被打回第一节。翻章走 select()，那里的 replace 一定带章，不会触发。 */
watch(
  () => route.query.chapterId,
  (now, before) => {
    if (!now && before) void load()
  }
)

interface FlatChapter {
  id: string
  name: string
  level: number
  seq: number
  hasChildren: boolean
  /** 祖先链：折叠过滤只看它，不用在模板里递归 */
  ancestors: string[]
}

const tree = ref<Chapter[]>([])
const flat = ref<FlatChapter[]>([])
const chLoading = ref(true)
const expanded = ref<Set<string>>(new Set())
const keyword = ref('')

const chapter = ref<ChapterUnits | null>(null)
const loading = ref(false)
const error = ref('')
const bookName = ref('')

const drawer = ref(false)
const settingsOpen = ref(false)
const font = ref<FontKey>(readStore(FONT_STORE, 'md', ['sm', 'md', 'lg']))
const theme = ref<ThemeKey>(readStore(THEME_STORE, 'paper', ['paper', 'sepia', 'night']))
const bodyEl = ref<HTMLElement | null>(null)

function readStore<T extends string>(key: string, fallback: T, allowed: readonly T[]): T {
  const saved = localStorage.getItem(key)
  return saved && (allowed as readonly string[]).includes(saved) ? (saved as T) : fallback
}

function setFont(key: FontKey) {
  font.value = key
  localStorage.setItem(FONT_STORE, key)
}

function setTheme(key: ThemeKey) {
  theme.value = key
  localStorage.setItem(THEME_STORE, key)
}

function flatten(list: Chapter[], level = 1, ancestors: string[] = [], out: FlatChapter[] = []) {
  for (const c of list) {
    out.push({
      id: c.id,
      name: c.name,
      level,
      seq: c.seq,
      hasChildren: !!c.children?.length,
      ancestors
    })
    if (c.children?.length) flatten(c.children, level + 1, [...ancestors, c.id], out)
  }
  return out
}

/** 目录最多四级：更深的层级缩进停在第四级，不丢节点 */
function indent(level: number) {
  const lv = Math.min(Math.max(level, 1), 4)
  return `${(lv - 1) * 12}px`
}

const visible = computed(() => {
  const kw = keyword.value.trim()
  if (kw) return flat.value.filter((c) => c.name.includes(kw))
  return flat.value.filter((c) => c.ancestors.every((a) => expanded.value.has(a)))
})

const nextChapter = computed(() => {
  const i = flat.value.findIndex((c) => c.id === activeId.value)
  return i >= 0 && i + 1 < flat.value.length ? flat.value[i + 1] : null
})

/** 第一段不重复标题：章名已在一级标题里出现过时不再插小节标题 */
function showSection(i: number) {
  const list = chapter.value?.units || []
  const unit = list[i]
  if (!unit) return false
  if (unit.chapterTitle === chapter.value?.name) return false
  return i === 0 || list[i - 1].chapterId !== unit.chapterId
}

function toggle(id: string) {
  const next = new Set(expanded.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  expanded.value = next
}

function firstLeaf(list: Chapter[]): string {
  const all = flatten(list)
  return (all.find((c) => !c.hasChildren) || all[0])?.id || ''
}

async function select(id: string) {
  if (!id) return
  if (id !== activeId.value) {
    chapter.value = null
  }
  activeId.value = id
  drawer.value = false
  // 点目录是明确动作，翻过去就该记成新位置（进入时的自动定位不算）
  armed = true
  startUnit.value = ''
  const node = flat.value.find((c) => c.id === id)
  if (node) {
    const next = new Set(expanded.value)
    node.ancestors.forEach((a) => next.add(a))
    expanded.value = next
  }
  const query: Record<string, unknown> = { ...route.query }
  delete query.unitId
  router.replace({ query: { ...query, chapterId: id } })
  await loadChapter()
}

async function loadChapter() {
  if (!activeId.value) return
  loading.value = true
  error.value = ''
  try {
    chapter.value = await chapterUnits(bookId.value, activeId.value)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '正文加载失败'
  } finally {
    loading.value = false
  }
  // 正文进 DOM 之后才能定位与挂观察器：之前这里在 loading=true 时调用，
  // 模板还停在"正文加载中…"，document.getElementById 与 querySelectorAll 都取不到节点，
  // 结果是既定位不到上次的段、也永远不写进度（FR-211 的根因）。
  await nextTick()
  scrollToAnchor()
  observeUnits()
}

/* 阅读进度：真的读过才记（FR-203、FR-211）
   进入页面要按上次位置定位，这次定位不算"读过"——以前观察器一挂上就把首段写回库，
   于是每本书的位置都被刷成第一节。现在只有用户自己滚动（或点目录翻章）才开闸。 */
let saveTimer: number | undefined
let pendingUnitId = ''
let observer: IntersectionObserver | null = null
let armed = false

function scheduleSave(unitId: string) {
  if (!armed) return
  if (!unitId || !bookId.value || !activeId.value) return
  pendingUnitId = unitId
  window.clearTimeout(saveTimer)
  saveTimer = window.setTimeout(flushSave, 2000)
}

function flushSave() {
  window.clearTimeout(saveTimer)
  const unitId = pendingUnitId
  pendingUnitId = ''
  if (unitId) saveProgress(bookId.value, activeId.value, unitId).catch(() => {})
}

function observeUnits() {
  observer?.disconnect()
  const root = bodyEl.value
  if (!root || typeof IntersectionObserver === 'undefined') return
  // root 用视口而不是正文容器：正文不是独立滚动区（整页随窗口滚），
  // 拿容器当 root 时"段相对容器"的位置在滚动中不变，回调只会在挂载时来一次，
  // 于是无论读多久都只记下第一段（这就是"历史总停在卷首"的另一半原因）。
  observer = new IntersectionObserver(
    (entries) => {
      const hit = entries.find((e) => e.isIntersecting)
      const unitId = (hit?.target as HTMLElement | undefined)?.dataset.unit
      if (unitId) scheduleSave(unitId)
    },
    { root: null, rootMargin: '-72px 0px -62% 0px', threshold: 0 }
  )
  root.querySelectorAll<HTMLElement>('.unit').forEach((el) => observer?.observe(el))
}

/** 进入时定位：本次进入要落到的那一段（来自续读条或本书上次位置） */
function scrollToAnchor() {
  const id = startUnit.value
  startUnit.value = ''
  if (!id) return
  const el = document.getElementById(`u-${id}`)
  if (!el) return
  armed = false // 定位引发的滚动不是阅读动作，不写进度
  el.scrollIntoView({ block: 'center' })
}

/** 用户真的动手了才开闸：滚轮、触摸、键盘翻页都算 */
function onUserInput() {
  armed = true
}

onMounted(() => {
  window.addEventListener('wheel', onUserInput, { passive: true })
  window.addEventListener('touchstart', onUserInput, { passive: true })
  window.addEventListener('keydown', onUserInput)
})

onBeforeUnmount(() => {
  flushSave()
  observer?.disconnect()
  readingTitle.value = ''
  window.removeEventListener('wheel', onUserInput)
  window.removeEventListener('touchstart', onUserInput)
  window.removeEventListener('keydown', onUserInput)
})

function goFormula(id: string) {
  router.push(`/v3/formula/${id}`)
}

/** 本书上次读到哪一章哪一段；没读过返回 null（FR-211） */
async function savedPosition() {
  try {
    const list = await progressByBooks()
    return list.find((p) => p.bookId === bookId.value) || null
  } catch {
    return null
  }
}

async function load() {
  chLoading.value = true
  error.value = ''
  try {
    const all = await books()
    bookName.value = all.find((b) => b.bookId === bookId.value)?.name || ''
    readingTitle.value = bookName.value
    tree.value = await chapters(bookId.value)
    flat.value = flatten(tree.value)
    // 默认展开两级：一本书通常只有一两个一级章，全折叠等于没有目录
    expanded.value = new Set(flat.value.filter((c) => c.level <= 2 && c.hasChildren).map((c) => c.id))

    // 起点：地址里的章段 → 本书上次位置 → 第一个叶子章。进入只定位，不写进度。
    let chapterId = String(route.query.chapterId || '')
    let unitId = String(route.query.unitId || '')
    if (!chapterId) {
      const saved = await savedPosition()
      if (saved) {
        chapterId = saved.chapterId
        unitId = saved.unitId
      }
    }
    if (!chapterId || !flat.value.some((c) => c.id === chapterId)) {
      chapterId = firstLeaf(tree.value)
      unitId = ''
    }
    activeId.value = chapterId
    startUnit.value = unitId

    const node = flat.value.find((c) => c.id === activeId.value)
    if (node) {
      const next = new Set(expanded.value)
      node.ancestors.forEach((a) => next.add(a))
      expanded.value = next
    }
    await loadChapter()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '目录加载失败'
  } finally {
    chLoading.value = false
  }
}

watch(bookId, () => {
  activeId.value = ''
  startUnit.value = ''
  chapter.value = null
  // 换书时地址里的章段属于上一本，先清掉再加载，否则新书对不上目录、也不会去取该书上次位置
  const stale = route.query.chapterId || route.query.unitId
  if (stale) void router.replace({ query: {} }).then(load)
  else void load()
})

onMounted(load)
</script>

<style scoped>
.v3-reader {
  --rd-font: 17px;
  --rd-bg: transparent;
  --rd-text: var(--text);
  --rd-muted: var(--text-2);
  --rd-panel: var(--surface);
  --rd-line: var(--border);
  max-width: 1180px;
  margin: 0 auto;
  padding: 24px 20px 96px;
  color: var(--rd-text);
}
.v3-reader.font-sm { --rd-font: 15px; }
.v3-reader.font-lg { --rd-font: 19.5px; }

/* 三种主题只换底色与字色，不动字号与排版 */
.v3-reader.theme-paper {
  --rd-bg: transparent;
  --rd-text: var(--text);
  --rd-muted: var(--text-2);
  --rd-panel: var(--surface);
  --rd-line: var(--border);
}
.v3-reader.theme-sepia {
  --rd-bg: #fbf5e6;
  --rd-text: #3b2f22;
  --rd-muted: #7a6a52;
  --rd-panel: #fffcf2;
  --rd-line: rgba(122, 106, 82, 0.22);
  border-radius: 14px;
}
.v3-reader.theme-night {
  --rd-bg: #131a21;
  --rd-text: #c9d5df;
  --rd-muted: #8a9aaa;
  --rd-panel: #1a232c;
  --rd-line: rgba(201, 213, 223, 0.16);
  border-radius: 14px;
}
.v3-reader.theme-sepia,
.v3-reader.theme-night {
  background: var(--rd-bg);
}

.head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}
.head .book {
  font-size: 13px;
  color: var(--rd-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.spacer {
  flex: 1;
}

.settings {
  display: grid;
  gap: 8px;
  padding: 12px 14px;
  margin-bottom: 14px;
  border: 1px solid var(--rd-line);
  border-radius: 12px;
  background: var(--rd-panel);
}
.s-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.s-k {
  font-size: 12.5px;
  color: var(--rd-muted);
  width: 32px;
}
.s-opts {
  display: flex;
  gap: 6px;
}
.s-opt {
  padding: 4px 12px;
  font-size: 12.5px;
  border: 1px solid var(--rd-line);
  border-radius: 999px;
  background: transparent;
  color: var(--rd-text);
  cursor: pointer;
}
.s-opt.on {
  border-color: var(--primary);
  background: var(--primary-soft);
  color: var(--primary-deep);
  font-weight: 600;
}

.layout {
  display: grid;
  grid-template-columns: 268px minmax(0, 1fr);
  gap: 24px;
  align-items: start;
}

.toc {
  position: sticky;
  top: 76px;
  max-height: calc(100vh - 120px);
  display: flex;
  flex-direction: column;
  padding: 12px !important;
  border: 1px solid var(--rd-line);
  border-radius: 12px;
  background: var(--rd-panel);
}
.toc-h {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}
.toc-search {
  flex: 1;
  min-width: 0;
  padding: 6px 10px;
  font: inherit;
  font-size: 12.5px;
  color: var(--rd-text);
  background: transparent;
  border: 1px solid var(--rd-line);
  border-radius: 8px;
}
.toc-search:focus {
  outline: none;
  border-color: var(--primary);
}
.toc-list {
  overflow: auto;
  padding-right: 2px;
}
.node-row {
  display: flex;
  align-items: center;
  gap: 2px;
}
.twist {
  flex: none;
  width: 18px;
  height: 22px;
  padding: 0;
  border: none;
  background: none;
  color: var(--rd-muted);
  font-size: 11px;
  cursor: pointer;
}
.twist.ghost {
  cursor: default;
}
.node {
  flex: 1;
  min-width: 0;
  padding: 5px 6px;
  border: none;
  border-radius: 6px;
  background: none;
  color: var(--rd-text);
  font-size: 13px;
  line-height: 1.45;
  text-align: left;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.node:hover {
  background: var(--surface-2);
}
.node.on {
  background: var(--primary-soft);
  color: var(--primary-deep);
  font-weight: 600;
}

.body {
  min-width: 0;
}
.crumb {
  font-size: 12.5px;
  color: var(--rd-muted);
  margin-bottom: 10px;
}
.crumb-more {
  margin-left: 4px;
}

.sheet {
  padding: 8px 0 0;
}
.ch-title {
  margin: 0 0 22px;
  font-family: "Noto Serif SC", serif;
  font-size: 24px;
  line-height: 1.5;
  color: var(--rd-text);
}
.sec-title {
  margin: 30px 0 10px;
  font-family: "Noto Serif SC", serif;
  color: var(--rd-text);
}
.sec-title.lv2 {
  font-size: 19px;
}
.sec-title.lv3 {
  font-size: 16.5px;
  color: var(--rd-muted);
}
.sec-title.lv4 {
  font-size: 15px;
  color: var(--rd-muted);
  font-weight: 500;
}

/* 连续阅读：段与段之间只留呼吸感，不画表格线 */
.unit {
  padding: 6px 0 10px;
}
.unit .text {
  font-family: "Noto Serif SC", serif;
  font-size: var(--rd-font);
  line-height: 2.05;
  color: var(--rd-text);
  white-space: pre-wrap;
  text-align: justify;
}
.clause {
  margin-right: 6px;
  font-size: 0.78em;
  color: var(--rd-muted);
  vertical-align: 0.15em;
}
.mentions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
  opacity: 0.9;
}

.tail {
  margin-top: 34px;
  padding-top: 18px;
  border-top: 1px solid var(--rd-line);
  display: flex;
  justify-content: center;
}

.err {
  color: var(--error);
  padding: 20px 0;
}

.only-mobile {
  display: none;
}

@media (max-width: 860px) {
  .v3-reader {
    padding: 16px 14px 80px;
  }
  .layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .only-mobile {
    display: inline-flex;
  }
  /* 手机端：目录改抽屉，正文占满屏 */
  .toc {
    position: fixed;
    z-index: 40;
    inset: 0 auto 0 0;
    width: 82vw;
    max-width: 320px;
    max-height: none;
    border-radius: 0 14px 14px 0;
    transform: translateX(-102%);
    transition: transform 0.22s ease;
  }
  .toc.open {
    transform: translateX(0);
  }
  .mask {
    position: fixed;
    inset: 0;
    z-index: 30;
    background: rgba(10, 30, 50, 0.32);
  }
}
</style>
