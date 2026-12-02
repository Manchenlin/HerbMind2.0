<template>
  <div class="page-head">
    <span class="ph-bar"></span>
    <h1>选择题练习 · 按章节</h1>
  </div>

  <div v-if="loading" class="card">
    <p class="muted">正在加载题库…</p>
  </div>

  <div v-else-if="error" class="card">
    <p class="muted" style="color: #a32d2d; margin-bottom: 12px">{{ error }}</p>
    <button class="btn ghost sm" @click="load">重试</button>
  </div>

  <template v-else>
    <div class="bank-intro card">
      <span class="intro-ic">题</span>
      <div>
        <b>按经典 · 章节逐题练习</b>
        <p class="muted">
          共 {{ bookCount }} 部经典、{{ nodeCount }} 个章节、{{ questionCount }} 道题。
          每道题可选四种题型：辨方、组成、归章、归书，提交后即看解析。
        </p>
      </div>
    </div>

    <div class="bank-grid">
      <!-- 左栏：经典 → 章节 -->
      <aside class="card side">
        <h3 style="margin-bottom: 12px">经典 / 章节</h3>
        <div v-for="b in books" :key="b.id" class="book-group">
          <div class="book-title">{{ b.title }}</div>
          <div class="node-list">
            <button
              v-for="n in b.nodes"
              :key="n.id"
              class="node-item"
              :class="{ active: n.id === nodeId }"
              @click="selectNode(b.id, n.id)"
            >
              <span class="node-name">{{ n.title }}</span>
              <span class="node-count">{{ n.questions?.length ?? n.formulaCount }}</span>
            </button>
          </div>
        </div>
      </aside>

      <!-- 右栏：本章节的每一道题 -->
      <section class="card main">
        <template v-if="currentNode">
          <div class="main-head">
            <div>
              <h3>{{ currentNode.title }}</h3>
              <p class="muted" style="font-size: 13px">
                {{ currentBook?.title }} · 共 {{ questions.length }} 道题
              </p>
            </div>
            <div class="type-filter">
              <button
                v-for="t in QUESTION_TYPES"
                :key="t.code"
                class="type-chip"
                :class="{ on: filter === t.code }"
                @click="filter = filter === t.code ? '' : t.code"
              >
                {{ t.label }}
              </button>
            </div>
          </div>

          <div v-if="!questions.length" class="muted" style="padding: 30px 0; text-align: center">
            该章节暂无题目。
          </div>

          <div v-else class="q-list">
            <div v-for="(q, i) in questions" :key="q.id" class="q-item">
              <div class="q-idx">{{ String(i + 1).padStart(2, '0') }}</div>
              <div class="q-body">
                <div class="q-title">{{ q.title }}</div>
                <div class="q-symptom">{{ q.symptom || '（该方未录入症象，仍可练组成 / 归章 / 归书题）' }}</div>
                <div class="q-types">
                  <button
                    v-for="t in availableTypes(q)"
                    :key="t.code"
                    class="qtype-btn"
                    :class="[`qt-${t.code}`]"
                    :disabled="starting === `${q.id}:${t.code}`"
                    @click="start(q, t.code)"
                  >
                    <span class="qt-ic">{{ t.icon }}</span>
                    {{ starting === `${q.id}:${t.code}` ? '出题…' : t.label }}
                  </button>
                </div>
              </div>
            </div>
          </div>

          <p v-if="startError" class="muted" style="color: #a32d2d; margin-top: 12px">
            {{ startError }}
          </p>
        </template>

        <div v-else class="muted" style="padding: 40px 0; text-align: center">
          请从左侧选择一个章节。
        </div>
      </section>
    </div>
  </template>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  getTrainOptions,
  startSession,
  QUESTION_TYPES,
  type TrainOptions,
  type BankQuestion
} from '@/api/train'

const router = useRouter()

const data = ref<TrainOptions | null>(null)
const loading = ref(true)
const error = ref('')
const bookId = ref('')
const nodeId = ref('')
const filter = ref('')
const starting = ref('')
const startError = ref('')

const books = computed(() => data.value?.books ?? [])
const currentBook = computed(() => books.value.find((b) => b.id === bookId.value))
const currentNode = computed(() => currentBook.value?.nodes.find((n) => n.id === nodeId.value))

const bookCount = computed(() => books.value.length)
const nodeCount = computed(() => books.value.reduce((s, b) => s + b.nodes.length, 0))
const questionCount = computed(() =>
  books.value.reduce(
    (s, b) => s + b.nodes.reduce((t, n) => t + (n.questions?.length ?? n.formulaCount), 0),
    0
  )
)

const questions = computed(() => {
  const list = currentNode.value?.questions ?? []
  return filter.value ? list.filter((q) => q.types.includes(filter.value)) : list
})

function availableTypes(q: BankQuestion) {
  return QUESTION_TYPES.filter((t) => q.types.includes(t.code))
}

function selectNode(bid: string, nid: string) {
  bookId.value = bid
  nodeId.value = nid
  startError.value = ''
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const res = await getTrainOptions()
    data.value = res
    const first = res.books?.find((b) => b.nodes?.length)
    if (first) selectNode(first.id, first.nodes[0].id)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

async function start(q: BankQuestion, qtype: string) {
  if (!nodeId.value || starting.value) return
  const key = `${q.id}:${qtype}`
  starting.value = key
  startError.value = ''
  try {
    const question = await startSession(nodeId.value, qtype, q.id)
    sessionStorage.setItem('hm_question', JSON.stringify(question))
    router.push(`/train/session/${question.sessionId}`)
  } catch (e) {
    startError.value = e instanceof Error ? e.message : '出题失败，请稍后再试'
  } finally {
    starting.value = ''
  }
}

onMounted(load)
</script>

<style scoped>
.bank-intro {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 20px;
  padding: 16px 20px;
  background: linear-gradient(120deg, rgba(10, 132, 255, 0.08), rgba(255, 255, 255, 0.6));
  border: 1px solid rgba(10, 132, 255, 0.16);
}
.intro-ic {
  width: 44px;
  height: 44px;
  flex: none;
  border-radius: 13px;
  display: grid;
  place-items: center;
  font-family: 'Noto Serif SC', serif;
  font-size: 20px;
  font-weight: 700;
  color: #fff;
  background: linear-gradient(135deg, #4fa8ff, #0a6fe8);
  box-shadow: 0 8px 18px rgba(10, 110, 220, 0.22);
}
.bank-intro b { font-size: 15px; }
.bank-intro p { margin: 4px 0 0; font-size: 13px; line-height: 1.6; }

.bank-grid {
  display: grid;
  grid-template-columns: 280px 1fr;
  gap: 18px;
  align-items: start;
}
.side { padding: 16px; max-height: 76vh; overflow-y: auto; }
.main { padding: 18px 20px; }

.book-group { margin-bottom: 16px; }
.book-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--primary-deep);
  margin-bottom: 8px;
  padding-left: 2px;
}
.node-list { display: grid; gap: 4px; }
.node-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 8px 10px;
  border: 1px solid transparent;
  border-radius: 9px;
  background: transparent;
  cursor: pointer;
  text-align: left;
  color: var(--text);
  font-size: 13px;
  transition: all 0.15s;
}
.node-item:hover { background: var(--surface-2); }
.node-item.active {
  background: var(--primary-soft);
  border-color: rgba(10, 132, 255, 0.25);
  color: var(--primary-deep);
  font-weight: 700;
}
.node-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.node-count {
  flex: none;
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 999px;
  background: rgba(10, 132, 255, 0.1);
  color: var(--primary-deep);
}

.main-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 14px;
  flex-wrap: wrap;
  margin-bottom: 16px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--line);
}
.main-head h3 { font-size: 17px; }
.type-filter { display: flex; gap: 6px; flex-wrap: wrap; }
.type-chip {
  padding: 5px 11px;
  font-size: 12px;
  border-radius: 999px;
  border: 1px solid var(--border-strong);
  background: rgba(255, 255, 255, 0.6);
  color: var(--muted);
  cursor: pointer;
  transition: all 0.15s;
}
.type-chip:hover { border-color: var(--primary); color: var(--primary-deep); }
.type-chip.on { background: var(--primary); border-color: var(--primary); color: #fff; }

.q-list { display: grid; gap: 10px; }
.q-item {
  display: flex;
  gap: 14px;
  padding: 14px 15px;
  border-radius: 13px;
  border: 1px solid var(--border);
  background: rgba(255, 255, 255, 0.5);
  transition: all 0.16s;
}
.q-item:hover {
  border-color: rgba(10, 132, 255, 0.35);
  background: rgba(255, 255, 255, 0.85);
  box-shadow: 0 6px 16px rgba(10, 110, 220, 0.08);
}
.q-idx {
  flex: none;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-family: 'Noto Serif SC', serif;
  font-size: 14px;
  font-weight: 700;
  color: var(--primary-deep);
  background: var(--primary-soft);
}
.q-body { flex: 1; min-width: 0; }
.q-title { font-size: 15px; font-weight: 700; margin-bottom: 3px; }
.q-symptom {
  font-size: 12.5px;
  color: var(--muted);
  line-height: 1.6;
  margin-bottom: 10px;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.q-types { display: flex; gap: 7px; flex-wrap: wrap; }
.qtype-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px 5px 6px;
  border-radius: 9px;
  border: 1px solid var(--border-strong);
  background: #fff;
  color: var(--text);
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s;
}
.qtype-btn:hover:not(:disabled) { transform: translateY(-1px); box-shadow: 0 4px 10px rgba(10, 110, 220, 0.12); }
.qtype-btn:disabled { opacity: 0.55; cursor: wait; }
.qt-ic {
  width: 22px;
  height: 22px;
  border-radius: 6px;
  display: grid;
  place-items: center;
  font-family: 'Noto Serif SC', serif;
  font-size: 12px;
  font-weight: 700;
  color: #fff;
}
.qt-formula .qt-ic { background: linear-gradient(135deg, #4fa8ff, #0a6fe8); }
.qt-herb .qt-ic { background: linear-gradient(135deg, #5fd3a6, #159e6c); }
.qt-node .qt-ic { background: linear-gradient(135deg, #ffb340, #f07a00); }
.qt-book .qt-ic { background: linear-gradient(135deg, #b18cff, #7145d6); }
.qt-formula:hover { border-color: #0a6fe8; color: #0a6fe8; }
.qt-herb:hover { border-color: #159e6c; color: #159e6c; }
.qt-node:hover { border-color: #f07a00; color: #f07a00; }
.qt-book:hover { border-color: #7145d6; color: #7145d6; }

@media (max-width: 900px) {
  .bank-grid { grid-template-columns: 1fr; }
  .side { max-height: 260px; }
}
</style>
