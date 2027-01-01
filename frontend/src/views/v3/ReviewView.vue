<template>
  <div>
    <div class="page-head">
      <span class="ph-bar"></span>
      <div>
        <h1>复习</h1>
        <p class="muted">按 1／2／4／7／15／30 天六档间隔。</p>
      </div>
      <button class="btn ghost sm" @click="load">刷新</button>
    </div>

    <div class="grid cols-2" style="margin-bottom:16px">
      <div class="card"><div style="font-size:30px;font-weight:700">{{ summary?.dueCount ?? '—' }}</div><div class="muted small">今日到期</div></div>
      <div class="card"><div style="font-size:30px;font-weight:700">{{ summary?.streakDays ?? '—' }}</div><div class="muted small">连续学习天数</div></div>
    </div>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="err">{{ error }}</p>
    <div v-else-if="!items.length" class="muted">今天没有到期的复习。</div>

    <article v-for="it in items" :key="it.reviewItemId" class="card item">
      <div class="ihead">
        <span class="tag">第 {{ it.intervalIndex + 1 }} 档 · {{ it.intervalDays }} 天</span>
        <span class="muted small">到期 {{ it.dueAt?.slice(0, 10) }}</span>
      </div>
      <template v-if="it.question">
        <p v-if="it.bookName" class="small muted">出自《{{ it.bookName }}》</p>
        <p class="stem">{{ it.question.stem }}</p>
        <div class="opts">
          <button v-for="o in it.question.options" :key="o.id" class="opt" :class="{ on: picks[it.reviewItemId] === o.id }" @click="picks[it.reviewItemId] = o.id">{{ o.id }}. {{ o.text }}</button>
        </div>
        <button class="btn primary sm" :disabled="!picks[it.reviewItemId]" @click="submit(it)">提交</button>
        <p v-if="fb[it.reviewItemId]" :class="fb[it.reviewItemId].correct ? 'ok' : 'no'">
          {{ fb[it.reviewItemId].correct ? '答对' : `答错，正确：${fb[it.reviewItemId].correctText}` }}
        </p>
      </template>
      <template v-else>
        <p class="muted small">{{ it.objectType === 'question' ? '该题已下架或删除，无需再复习。' : '该条目没有可作答的题目。' }}</p>
        <RouterLink v-if="it.source" class="btn ghost sm" :to="`/v3/unit/${it.objectId}`">查看原文</RouterLink>
      </template>
    </article>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { answerExercise, reviewsDue, reviewsSummary, type AnswerResult, type ReviewItem } from '@/api/v3/app'

const summary = ref<{ dueCount: number; streakDays: number } | null>(null)
const items = ref<ReviewItem[]>([])
const loading = ref(true)
const error = ref('')
const picks = reactive<Record<string, string>>({})
const fb = reactive<Record<string, AnswerResult>>({})

async function submit(it: ReviewItem) {
  if (!it.question) return
  try { fb[it.reviewItemId] = await answerExercise(it.question.questionId, picks[it.reviewItemId]) }
  catch (e) { alert(e instanceof Error ? e.message : '判分失败') }
}
async function load() {
  loading.value = true
  error.value = ''
  try {
    const [s, d] = await Promise.all([reviewsSummary(), reviewsDue(20)])
    summary.value = s
    items.value = d.list
  } catch (e) { error.value = e instanceof Error ? e.message : '加载失败' }
  finally { loading.value = false }
}
onMounted(load)
</script>

<style scoped>
.item { margin-bottom: 12px; }
.ihead { display: flex; gap: 10px; align-items: center; margin-bottom: 8px; }
.stem { font-size: 15.5px; margin-bottom: 10px; }
.opts { display: grid; gap: 8px; margin-bottom: 10px; }
.opt { text-align: left; border: 1px solid var(--border); background: var(--surface); padding: 9px 13px; border-radius: 9px; cursor: pointer; }
.opt.on { border-color: var(--primary); background: var(--primary-soft); }
.ok { color: #15803d; margin-top: 8px; }
.no { color: var(--error); margin-top: 8px; }
</style>
