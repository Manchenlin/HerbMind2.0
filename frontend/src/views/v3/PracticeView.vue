<template>
  <div>
    <div class="page-head">
      <span class="ph-bar"></span>
      <div>
        <h1>练习</h1>
        <p class="muted">选择题 / 组成匹配 / 类方比较；判分后给依据原文。</p>
      </div>
      <RouterLink class="btn ghost sm" to="/v3/wrong">错题本</RouterLink>
    </div>

    <form class="card" @submit.prevent="generate">
      <div class="grid cols-4">
        <div class="field">
          <label>题型</label>
          <select v-model="type" class="input">
            <option>选择题</option>
            <option>组成匹配</option>
            <option>类方比较</option>
          </select>
        </div>
        <div class="field">
          <label>书目（可选）</label>
          <select v-model="bookId" class="input">
            <option value="">不限</option>
            <option v-for="b in bookList" :key="b.bookId" :value="b.bookId">{{ b.name }}</option>
          </select>
        </div>
        <div class="field">
          <label>题量</label>
          <input v-model.number="size" class="input" type="number" min="1" max="20" />
        </div>
        <div class="field" style="display:flex;align-items:flex-end">
          <button class="btn primary" style="width:100%" :disabled="loading">{{ loading ? '出题中…' : '出题' }}</button>
        </div>
      </div>
      <p v-if="error" class="err">{{ error }}</p>
    </form>

    <article v-for="(q, i) in questions" :key="q.questionId" class="card q">
      <div class="qhead">
        <span class="tag">{{ q.type }}</span>
        <span v-if="q.origin === '题库'" class="tag" style="margin-left:6px">题库题</span>
        <span class="muted small">第 {{ i + 1 }} 题</span>
      </div>
      <p class="stem">{{ q.stem }}</p>
      <div class="opts">
        <button
          v-for="o in q.options"
          :key="o.id"
          class="opt"
          :class="{ on: picks[q.questionId] === o.id, right: result[q.questionId]?.correctOptionId === o.id, wrong: result[q.questionId] && picks[q.questionId] === o.id && !result[q.questionId].correct }"
          @click="pick(q.questionId, o.id)"
        >{{ o.id }}. {{ o.text }}</button>
      </div>
      <div v-if="result[q.questionId]" class="fb">
        <p :class="result[q.questionId].correct ? 'ok' : 'no'">
          {{ result[q.questionId].correct ? '答对了' : `答错，正确答案：${result[q.questionId].correctText}` }}
        </p>
        <blockquote v-for="e in result[q.questionId].evidence" :key="e.unitId" class="quote small">
          {{ e.displayText }}
          <footer class="muted">{{ e.source.bookTitle }} · {{ e.source.chapterTitle }}</footer>
        </blockquote>
        <p v-if="!result[q.questionId].evidence.length" class="small muted">
          {{ result[q.questionId].bookName
            ? `出自《${result[q.questionId].bookName}》（该题来自题库，没有可回看的原文依据）`
            : '该题没有可回看的原文依据' }}
        </p>
      </div>
    </article>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { answerExercise, books as listBooks, makeExercises, type AnswerResult, type Book, type Question } from '@/api/v3/app'

const bookList = ref<Book[]>([])
const type = ref('选择题')
const bookId = ref('')
const size = ref(5)
const loading = ref(false)
const error = ref('')
const questions = ref<Question[]>([])
const picks = reactive<Record<string, string>>({})
const result = reactive<Record<string, AnswerResult>>({})

async function generate() {
  error.value = ''
  loading.value = true
  try {
    const res = await makeExercises({ type: type.value, bookId: bookId.value || undefined, size: size.value })
    questions.value = res.questions
    Object.keys(picks).forEach((k) => delete picks[k])
    Object.keys(result).forEach((k) => delete result[k])
  } catch (e) {
    error.value = e instanceof Error ? e.message : '出题失败'
  } finally {
    loading.value = false
  }
}
async function pick(qid: string, optionId: string) {
  if (result[qid]) return
  picks[qid] = optionId
  try {
    result[qid] = await answerExercise(qid, optionId)
  } catch (e) {
    alert(e instanceof Error ? e.message : '判分失败')
  }
}
onMounted(async () => {
  try { bookList.value = await listBooks() } catch { /* 忽略 */ }
  generate()
})
</script>

<style scoped>
.grid.cols-4 { grid-template-columns: repeat(4, minmax(0,1fr)); }
.q { margin-top: 14px; }
.qhead { display: flex; gap: 10px; align-items: center; margin-bottom: 8px; }
.stem { font-size: 15.5px; margin-bottom: 12px; }
.opts { display: grid; gap: 8px; }
.opt { text-align: left; border: 1px solid var(--border); background: var(--surface); padding: 10px 14px; border-radius: 9px; font-size: 14px; cursor: pointer; }
.opt.on { border-color: var(--primary); background: var(--primary-soft); }
.opt.right { border-color: #16a34a; background: #ecfdf3; }
.opt.wrong { border-color: var(--error); background: #fef3f2; }
.fb { margin-top: 12px; }
.ok { color: #15803d; font-weight: 600; }
.no { color: var(--error); font-weight: 600; }
@media (max-width: 900px) { .grid.cols-4 { grid-template-columns: 1fr; } }
</style>
