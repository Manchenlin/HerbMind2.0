<template>
  <div class="page narrow">
    <div class="page-head">
      <span class="ph-bar"></span>
      <div>
        <h1>提问</h1>
        <p class="muted">基于语料的检索式回答，答案附出处；库内无原文时由模型按通用知识作答并明确标注。</p>
      </div>
    </div>

    <form class="card" @submit.prevent="submit">
      <div class="field">
        <label>问题</label>
        <textarea v-model="question" class="input" placeholder="如：桂枝汤和麻黄汤的区别是什么？"></textarea>
      </div>
      <div class="field">
        <label>限定书目（可选）</label>
        <select v-model="bookId" class="input">
          <option value="">不限</option>
          <option v-for="b in bookList" :key="b.bookId" :value="b.bookId">{{ b.name }}</option>
        </select>
      </div>
      <button class="btn primary" :disabled="loading">{{ loading ? '思考中…' : '提问' }}</button>
      <p v-if="error" class="err">{{ error }}</p>
    </form>

    <div v-if="res" class="card" style="margin-top:16px">
      <span class="chip on">{{ statusLabel(res.status) }}</span>
      <div
        v-if="res.generation && res.generation.channel"
        style="margin-top:10px;padding:10px 12px;border-left:4px solid #c9770a;background:#fff7e6;border-radius:4px"
      >
        <p style="margin:0;font-weight:600">{{ res.generation.disclaimer }}</p>
        <p class="small" style="margin:6px 0 0">
          <template v-if="res.generation.channel === 'model'">
            本书未收录该问题的原文，以下是模型凭通用知识生成的介绍，不是典籍原文；涉及用法用量请以原文或教材为准。
          </template>
          <template v-else>
            以下是模型对检索到的原文做的归纳，每句都能在下方出处里找到原句。
          </template>
          <template v-if="res.generation.model">（模型：{{ res.generation.model }}）</template>
        </p>
      </div>
      <template v-if="res.answer">
        <div v-for="(seg, i) in res.answer.segments" :key="i" style="margin-top:10px">
          <p style="white-space:pre-wrap">{{ seg.text }}</p>
          <p v-for="c in seg.citations" :key="c.unitId" class="small muted">
            出处：{{ c.bookTitle }} · {{ c.chapterTitle }}<template v-if="c.clauseNo"> · 第 {{ c.clauseNo }} 条</template>
          </p>
        </div>
      </template>
      <p v-if="res.notice" class="muted">{{ res.notice }}</p>
      <blockquote v-for="s in res.sources" :key="s.unitId" class="quote" style="margin-top:12px">
        {{ s.displayText }}
        <footer class="small muted">{{ s.source.bookTitle }} · {{ s.source.chapterTitle }}</footer>
      </blockquote>
      <button v-if="res.status === 'refused'" class="btn ghost sm" style="margin-top:10px" @click="reportGap">上报缺口</button>
      <p v-if="gapMsg" class="small muted">{{ gapMsg }}</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ask, books as listBooks, reportGap as sendGap, type AskResult, type Book } from '@/api/v3/app'

const question = ref('')
const bookId = ref('')
const loading = ref(false)
const error = ref('')
const res = ref<AskResult | null>(null)
const bookList = ref<Book[]>([])
const gapMsg = ref('')

function statusLabel(s: string) {
  return s === 'answered' ? '已回答' : s === 'refused' ? '无法回答' : '降级回答'
}
async function submit() {
  error.value = ''
  if (!question.value.trim()) { error.value = '请输入问题'; return }
  loading.value = true
  try {
    res.value = await ask({ question: question.value.trim(), anchor: bookId.value ? { bookId: bookId.value } : undefined })
  } catch (e) { error.value = e instanceof Error ? e.message : '提问失败' }
  finally { loading.value = false }
}
async function reportGap() {
  try {
    const g = await sendGap({ questionText: question.value.trim(), bookId: bookId.value || undefined })
    gapMsg.value = `已上报缺口：${g.gapId}（${g.status}）`
  } catch (e) { gapMsg.value = e instanceof Error ? e.message : '上报失败' }
}
onMounted(async () => {
  try { bookList.value = await listBooks() } catch { /* 忽略 */ }
})
</script>
