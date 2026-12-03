<template>
  <div class="hall">
    <header class="head">
      <div class="eyebrow">HERBMIND · 书库</div>
      <h1>藏书</h1>
      <p class="intro">三部经典，一条脉络。<br />取下一本，从目录读起。</p>
      <div class="counts">
        <span><b>{{ books.length }}</b> 部</span>
        <span><b>{{ totalUnits }}</b> 条</span>
        <span><b>{{ totalFormulas }}</b> 方</span>
      </div>
    </header>

    <div v-if="loading" class="state">正在取书…</div>
    <div v-else-if="error" class="state">
      {{ error }}<br /><span class="hint">请确认后端与数据库已启动</span>
    </div>

    <section v-else class="row" aria-label="书目">
      <button
        v-for="(b, i) in books"
        :key="b.id"
        class="book"
        :class="[`tone-${i % 3}`, { 'is-opening': openingId === b.id }]"
        :style="{ '--i': i }"
        @click="open(b, i)"
      >
        <span class="cover-wrap">
          <span class="cover">
            <span class="cloth"></span>
            <span class="frame">
              <span class="title">{{ b.title }}</span>
              <span class="seal">本</span>
            </span>
            <span class="spine"></span>
            <span class="pages"></span>
          </span>
          <span class="shadow"></span>
        </span>

        <span class="info">
          <span class="name">{{ b.title }}</span>
          <span class="by">{{ metaOf(b) }}</span>
          <span class="nums">
            <span>{{ b.unitCount ?? '—' }} 条</span>
            <span>{{ b.formulaCount ?? '—' }} 方</span>
            <span>{{ b.caseCount ?? '—' }} 案</span>
          </span>
        </span>
      </button>

      <RouterLink to="/shelf/import" class="book add" :style="{ '--i': books.length }">
        <span class="cover-wrap">
          <span class="cover">
            <span class="cloth"></span>
            <span class="frame">
              <span class="plus">＋</span>
              <span class="title small">导入</span>
            </span>
            <span class="spine"></span>
            <span class="pages"></span>
          </span>
          <span class="shadow"></span>
        </span>
        <span class="info">
          <span class="name">导入新语料</span>
          <span class="by">DOCX / TXT / MD / CSV</span>
          <span class="nums"><span>一本新书，一次导入</span></span>
        </span>
      </RouterLink>
    </section>

    <p v-if="!loading && !error && !books.length" class="state">书库还没有语料。</p>

    <footer class="colophon">
      <span>本草心智 · 域1 内容域</span>
      <RouterLink to="/shelf">书架</RouterLink>
      <RouterLink to="/research">科研</RouterLink>
      <span class="hint">语料可插拔：新增书籍不需要改页面</span>
    </footer>

    <!-- ============ 翻书过场 ============ -->
    <Transition name="veil">
      <div v-if="opening" class="veil" aria-hidden="true">
        <div class="stage">
          <div class="opening-book" :class="`tone-${openingTone}`">
            <div class="inside">
              <div class="inside-head">
                <span class="inside-kicker">HERBMIND</span>
                <span class="inside-seal">本</span>
              </div>
              <div class="inside-title">{{ opening.title }}</div>
              <div class="inside-meta">{{ metaOf(opening) }}</div>
              <div class="inside-lines"></div>
              <div class="inside-foot">
                <span>{{ opening.unitCount ?? '—' }} 条 · {{ opening.formulaCount ?? '—' }} 方 · {{ opening.caseCount ?? '—' }} 案</span>
                <span class="loading">正在打开…</span>
              </div>
            </div>

            <span class="leaf leaf-1"></span>
            <span class="leaf leaf-2"></span>

            <span class="flip-cover">
              <span class="cloth"></span>
              <span class="frame">
                <span class="title">{{ opening.title }}</span>
                <span class="seal">本</span>
              </span>
              <span class="spine"></span>
            </span>
          </div>
        </div>
      </div>
    </Transition>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { getBooks, type Book } from '@/api/catalog'

const router = useRouter()
const books = ref<Book[]>([])
const loading = ref(true)
const error = ref('')

const opening = ref<Book | null>(null)
const openingId = ref('')
const openingTone = ref(0)

const totalUnits = computed(() => books.value.reduce((s, b) => s + (b.unitCount ?? 0), 0))
const totalFormulas = computed(() => books.value.reduce((s, b) => s + (b.formulaCount ?? 0), 0))

function metaOf(b: Book | null) {
  if (!b) return ''
  return [b.author, b.dynasty].filter(Boolean).join(' · ')
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    books.value = (await getBooks()) ?? []
  } catch (e) {
    error.value = e instanceof Error ? e.message : '书库加载失败'
  } finally {
    loading.value = false
  }
}

function open(b: Book, i: number) {
  localStorage.setItem('bookId', b.id)
  localStorage.setItem('bookTitle', b.title)

  const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  if (reduce) {
    router.push({ path: '/library', query: { bookId: b.id } })
    return
  }

  opening.value = b
  openingId.value = b.id
  openingTone.value = i % 3
  document.body.style.overflow = 'hidden'

  window.setTimeout(() => {
    document.body.style.overflow = ''
    router.push({ path: '/library', query: { bookId: b.id } })
  }, 1750)
}

onMounted(load)
</script>

<style scoped>
.hall {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: clamp(40px, 7vh, 90px) clamp(16px, 4vw, 48px) 48px;
  max-width: 1080px;
  margin: 0 auto;
}

/* ---------- 页眉 ---------- */
.head {
  text-align: center;
  margin-bottom: clamp(38px, 5vh, 64px);
  animation: fade 0.7s ease both;
}
.eyebrow {
  font-size: 11.5px;
  letter-spacing: 0.3em;
  color: #5b7291;
  margin-bottom: 18px;
}
.head h1 {
  font-family: "Noto Serif SC", "Songti SC", serif;
  font-size: clamp(40px, 5.6vw, 58px);
  letter-spacing: 0.3em;
  text-indent: 0.3em;
  color: #0b2545;
}
.intro {
  margin-top: 16px;
  font-family: "Noto Serif SC", "Songti SC", serif;
  font-size: 14.5px;
  line-height: 2;
  color: #4a6076;
}
.counts {
  display: flex;
  justify-content: center;
  gap: 26px;
  margin-top: 20px;
  font-size: 12px;
  color: #7b8da4;
}
.counts b {
  font-family: "Noto Serif SC", serif;
  font-size: 14px;
  color: #0b2545;
  margin-right: 4px;
}

/* ---------- 书排 ---------- */
.row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: clamp(18px, 3.4vw, 40px);
  align-items: end;
  perspective: 1400px;
  position: relative;
}
.row::after {
  content: "";
  grid-column: 1 / -1;
  height: 1px;
  margin-top: 6px;
  background: linear-gradient(90deg, transparent, rgba(200, 169, 106, 0.7) 18%, rgba(200, 169, 106, 0.7) 82%, transparent);
  animation: draw 1s 0.5s ease both;
}

.book {
  display: flex;
  flex-direction: column;
  gap: 18px;
  background: none;
  border: none;
  padding: 0;
  cursor: pointer;
  text-align: left;
  opacity: 0;
  transform: translateY(30px) rotateX(8deg);
  animation: rise 0.85s cubic-bezier(0.2, 0.75, 0.2, 1) forwards;
  animation-delay: calc(var(--i) * 110ms + 150ms);
  transition: opacity 0.35s ease, filter 0.35s ease;
}
.book.is-opening {
  opacity: 0.3;
}

/* 书体 */
.cover-wrap {
  position: relative;
  display: block;
  transform-style: preserve-3d;
}
.cover {
  position: relative;
  display: block;
  aspect-ratio: 2 / 3;
  border-radius: 3px 6px 6px 3px;
  overflow: hidden;
  transform-origin: left center;
  transition: transform 0.55s cubic-bezier(0.2, 0.75, 0.2, 1), box-shadow 0.55s ease;
  box-shadow: 0 12px 26px rgba(6, 30, 62, 0.28);
}
.book:hover .cover {
  transform: translateY(-12px) rotateY(-14deg) rotateZ(-1.2deg);
  box-shadow: 0 34px 56px rgba(6, 30, 62, 0.4);
}

/* 布面 */
.cloth {
  position: absolute;
  inset: 0;
  background:
    repeating-linear-gradient(90deg, rgba(255, 255, 255, 0.045) 0 1px, transparent 1px 3px),
    repeating-linear-gradient(0deg, rgba(0, 0, 0, 0.05) 0 1px, transparent 1px 3px),
    linear-gradient(150deg, #1b3a5c 0%, #12294a 55%, #0b1d36 100%);
}
.tone-1 .cloth {
  background:
    repeating-linear-gradient(90deg, rgba(255, 255, 255, 0.045) 0 1px, transparent 1px 3px),
    repeating-linear-gradient(0deg, rgba(0, 0, 0, 0.05) 0 1px, transparent 1px 3px),
    linear-gradient(150deg, #5a2a2a 0%, #421d1d 55%, #2d1414 100%);
}
.tone-2 .cloth {
  background:
    repeating-linear-gradient(90deg, rgba(255, 255, 255, 0.045) 0 1px, transparent 1px 3px),
    repeating-linear-gradient(0deg, rgba(0, 0, 0, 0.05) 0 1px, transparent 1px 3px),
    linear-gradient(150deg, #2f4a3f 0%, #223730 55%, #16241f 100%);
}

/* 烫金框 + 竖排书名 */
.frame {
  position: absolute;
  inset: 12px 10px 12px 14px;
  border: 1px solid rgba(214, 186, 122, 0.55);
  border-radius: 2px;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 18px 0;
}
.title {
  writing-mode: vertical-rl;
  font-family: "Noto Serif SC", "Songti SC", serif;
  font-size: clamp(20px, 2.4vw, 28px);
  letter-spacing: 0.28em;
  color: #e9d7ac;
  text-shadow: 0 1px 2px rgba(0, 0, 0, 0.4);
  max-height: 82%;
}
.title.small {
  font-size: 16px;
  letter-spacing: 0.2em;
  color: #8a99ad;
}
.plus {
  font-family: "Noto Serif SC", serif;
  font-size: 24px;
  color: #8a99ad;
  margin-right: 12px;
}
.seal {
  position: absolute;
  bottom: 14px;
  left: 14px;
  width: 18px;
  height: 24px;
  display: grid;
  place-items: center;
  font-family: "Noto Serif SC", serif;
  font-size: 10px;
  color: rgba(233, 215, 172, 0.85);
  border: 1px solid rgba(233, 215, 172, 0.55);
  border-radius: 2px;
}

/* 书脊、书口 */
.spine {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 9px;
  background: linear-gradient(90deg, rgba(0, 0, 0, 0.55), rgba(0, 0, 0, 0.15));
  box-shadow: inset -1px 0 0 rgba(255, 255, 255, 0.08);
}
.pages {
  position: absolute;
  right: 0;
  top: 3px;
  bottom: 3px;
  width: 5px;
  background: repeating-linear-gradient(180deg, #f4efe2 0 2px, #ded6c4 2px 3px);
  border-radius: 0 2px 2px 0;
  opacity: 0.9;
}

/* 落地影 */
.shadow {
  position: absolute;
  left: 4%;
  right: 4%;
  bottom: -10px;
  height: 16px;
  background: radial-gradient(ellipse at center, rgba(4, 22, 46, 0.4), transparent 70%);
  filter: blur(4px);
  transition: opacity 0.4s ease, transform 0.4s ease;
}
.book:hover .shadow {
  transform: scaleX(1.12);
  opacity: 0.85;
}

/* 信息 */
.info {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding-left: 2px;
}
.name {
  font-family: "Noto Serif SC", "Songti SC", serif;
  font-size: 19px;
  font-weight: 700;
  color: #0b2545;
  letter-spacing: 0.04em;
}
.by {
  font-size: 11px;
  letter-spacing: 0.16em;
  color: #7b8da4;
}
.nums {
  display: flex;
  gap: 12px;
  font-size: 11.5px;
  color: #51637a;
  font-variant-numeric: tabular-nums;
}

/* 导入 */
.add .cover {
  box-shadow: 0 10px 22px rgba(6, 30, 62, 0.16);
}
.add .cloth {
  background: #f4f1e8;
}
.add .frame {
  border-style: dashed;
  border-color: #b9c6d6;
  flex-direction: column;
  gap: 6px;
}
.add .name {
  color: #51637a;
  font-weight: 600;
}

/* 状态 / 页脚 */
.state {
  text-align: center;
  padding: 60px 0;
  color: #4a6076;
  font-size: 14px;
}
.hint {
  font-size: 12px;
  color: #8a99ad;
}
.colophon {
  display: flex;
  justify-content: center;
  gap: 22px;
  flex-wrap: wrap;
  margin-top: clamp(34px, 5vh, 56px);
  padding-top: 20px;
  border-top: 1px solid rgba(11, 37, 69, 0.12);
  font-size: 11.5px;
  color: #8a99ad;
}
.colophon a {
  color: #51637a;
}
.colophon a:hover {
  color: #0b2545;
}

/* ================= 翻书过场 ================= */
.veil {
  position: fixed;
  inset: 0;
  z-index: 300;
  display: grid;
  place-items: center;
  background: rgba(5, 18, 36, 0.9);
}
.stage {
  display: grid;
  place-items: center;
  perspective: 1600px;
  transform-style: preserve-3d;
  animation: stage-in 0.4s cubic-bezier(0.2, 0.75, 0.2, 1) both;
}
.opening-book {
  will-change: transform;
  position: relative;
  width: min(320px, 62vw);
  aspect-ratio: 2 / 3;
  transform-style: preserve-3d;
  animation: book-in 0.55s cubic-bezier(0.2, 0.75, 0.2, 1) both;
}

/* 内页 */
.inside {
  z-index: 1;
  position: absolute;
  inset: 0;
  border-radius: 4px 8px 8px 4px;
  background: linear-gradient(160deg, #fdfbf4 0%, #f6efdd 60%, #efe6d2 100%);
  box-shadow: 0 30px 70px rgba(0, 0, 0, 0.45);
  padding: clamp(22px, 3vw, 32px);
  display: flex;
  flex-direction: column;
  opacity: 1;
  overflow: hidden;
}
.inside::before {
  content: "";
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 26px;
  background: linear-gradient(90deg, rgba(70, 54, 28, 0.28), rgba(70, 54, 28, 0));
  pointer-events: none;
  z-index: 3;
}
.inside::after {
  content: "";
  position: absolute;
  inset: 0;
  background: repeating-linear-gradient(0deg, rgba(120, 96, 56, 0.05) 0 1px, transparent 1px 26px);
  pointer-events: none;
}
.inside-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 9px;
  letter-spacing: 0.28em;
  color: #9a8b6d;
}
.inside-seal {
  width: 16px;
  height: 22px;
  display: grid;
  place-items: center;
  border: 1px solid rgba(176, 141, 79, 0.6);
  color: #b08d4f;
  font-family: "Noto Serif SC", serif;
  font-size: 9px;
  letter-spacing: 0;
}
.inside-title {
  margin-top: 18px;
  font-family: "Noto Serif SC", "Songti SC", serif;
  font-size: clamp(24px, 3.2vw, 32px);
  font-weight: 700;
  letter-spacing: 0.14em;
  color: #1c2c3e;
}
.inside-meta {
  margin-top: 6px;
  font-size: 10.5px;
  letter-spacing: 0.16em;
  color: #8a7f68;
}
.inside-lines {
  flex: 1;
  margin-top: 20px;
  background: repeating-linear-gradient(0deg, rgba(70, 62, 48, 0.16) 0 1px, transparent 1px 14px);
  -webkit-mask-image: linear-gradient(180deg, #000 55%, transparent);
  mask-image: linear-gradient(180deg, #000 55%, transparent);
}
.inside-foot {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 10px;
  font-size: 10px;
  color: #8a7f68;
  font-variant-numeric: tabular-nums;
}
.inside-foot .loading {
  color: #b08d4f;
  letter-spacing: 0.08em;
}

/* 翻页 */
.leaf {
  position: absolute;
  inset: 0;
  border-radius: 4px 8px 8px 4px;
  background: linear-gradient(160deg, #fbf7ec, #efe7d5);
  box-shadow: 0 8px 18px rgba(0, 0, 0, 0.12);
  transform-origin: left center;
  opacity: 0;
}
.leaf-1 {
  animation: turn 0.5s 0.95s ease-in forwards;
}
.leaf-2 {
  animation: turn 0.55s 1.08s ease-in forwards;
  background: linear-gradient(160deg, #f7f2e4, #e9dfc9);
}

/* 封面 */
.flip-cover {
  z-index: 2;
  position: absolute;
  inset: 0;
  border-radius: 3px 7px 7px 3px;
  overflow: hidden;
  transform-origin: left center;
  transform-style: preserve-3d;
  backface-visibility: visible;
  box-shadow: 0 20px 40px rgba(0, 0, 0, 0.35);
  will-change: transform;
  animation: flip 1.2s 0.05s cubic-bezier(0.4, 0, 0.2, 1) forwards;
}
.flip-cover .title {
  font-size: clamp(20px, 2.6vw, 28px);
}
.flip-cover .frame {
  inset: 12px 10px 12px 14px;
}
.flip-cover .spine {
  width: 11px;
}
.flip-cover::after {
  content: "";
  position: absolute;
  inset: 0;
  background: linear-gradient(105deg, transparent 30%, rgba(240, 215, 154, 0.38) 48%, transparent 62%);
  transform: translateX(-130%);
  animation: sheen 1s 0.25s ease forwards;
  pointer-events: none;
}

/* 动画 */
.veil-enter-active,
.veil-leave-active {
  transition: opacity 0.25s ease;
}
.veil-enter-from,
.veil-leave-to {
  opacity: 0;
}
@keyframes stage-in {
  from { transform: translateY(24px) scale(0.96); opacity: 0; }
  to { transform: none; opacity: 1; }
}
@keyframes book-in {
  from { transform: rotateX(10deg); }
  to { transform: rotateX(0); }
}
@keyframes page-in {
  to { opacity: 1; }
}
@keyframes flip {
  0% { transform: rotateY(0deg); }
  100% { transform: rotateY(-118deg); }
}
@keyframes turn {
  0% { transform: rotateY(0deg); opacity: 0; }
  15% { opacity: 1; }
  100% { transform: rotateY(-120deg); opacity: 0; }
}
@keyframes sheen {
  to { transform: translateX(130%); }
}
@keyframes rise {
  to { opacity: 1; transform: none; }
}
@keyframes fade {
  from { opacity: 0; }
  to { opacity: 1; }
}
@keyframes draw {
  from { transform: scaleX(0); opacity: 0; }
  to { transform: scaleX(1); opacity: 1; }
}

@media (prefers-reduced-motion: reduce) {
  .book, .head, .row::after { animation: none; opacity: 1; transform: none; }
  .cover { transition: none; }
  .veil { display: none; }
}

@media (max-width: 860px) {
  .row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 26px;
  }
  .title {
    font-size: 20px;
  }
}
</style>
