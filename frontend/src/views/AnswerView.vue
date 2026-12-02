<template>

  <!-- 没有题面：直接访问 URL 或会话过期 -->
  <div v-if="!question" class="card">
    <h3 style="margin-bottom: 8px">这道题已经失效了</h3>
    <p class="muted" style="margin-bottom: 14px">
      题面只保存在本次练习里，刷新或直接打开链接会丢失。回练习台重新选一个单元即可。
    </p>
    <RouterLink class="btn primary sm" to="/train">回练习台</RouterLink>
  </div>

  <template v-else>
    <div class="title-row">
      <h1 class="serif" style="font-size: 24px">
        {{ question.nodeTitle || '练习' }} · 第 {{ question.index }} / {{ question.total }} 题
      </h1>
      <div class="muted">
        <span v-if="question.bookTitle">{{ question.bookTitle }} · </span>
        <span class="mono">{{ clock }}</span>
      </div>
    </div>

    <div class="grid" style="grid-template-columns: 1fr 300px">
      <section>
        <!-- 题面：辨方题给症象/舌脉，其余题型给方名等已知信息 -->
        <div class="card" style="margin-bottom: 16px">
          <div class="qtype-badge" :class="`qt-${question.questionType || 'formula'}`">
            {{ typeLabel }}
          </div>
          <h3 style="margin-bottom: 10px">
            {{ question.questionType === 'formula' ? '案例原文' : '题干信息' }}
          </h3>
          <template v-if="question.questionType === 'formula' || !question.questionType">
            <p><b>症象：</b>{{ question.symptoms || '（该案例未录入症状描述）' }}</p>
            <p v-if="question.signs" style="margin-top: 8px"><b>舌脉：</b>{{ question.signs }}</p>
          </template>
          <div v-else class="given-box">{{ question.given || '—' }}</div>
          <p class="stem-line">{{ question.stem }}</p>
        </div>

        <!-- 单选题作答区 -->
        <div v-if="!score" class="card">
          <h3 style="margin-bottom: 4px">请选择答案</h3>
          <p class="muted" style="margin-bottom: 16px">
            单项选择。提交后揭晓正确答案与解析。
          </p>

          <div class="options">
            <button
              v-for="opt in question.options || []"
              :key="opt.key"
              type="button"
              class="option"
              :class="{ picked: picked === opt.key }"
              @click="picked = opt.key"
            >
              <span class="opt-key">{{ opt.key }}</span>
              <span class="opt-text">{{ opt.text }}</span>
              <span class="opt-check">{{ picked === opt.key ? '●' : '' }}</span>
            </button>
          </div>
          <p v-if="!question.options?.length" class="muted" style="color: #a32d2d; margin-top: 10px">
            本题暂无可用选项，请回练习台换一题重试。
          </p>

          <p v-if="submitError" class="muted" style="color: #a32d2d; margin-bottom: 10px">
            {{ submitError }}
          </p>

          <div style="display: flex; gap: 10px; flex-wrap: wrap; margin-top: 18px">
            <button class="btn primary" :disabled="submitting || !picked" @click="submit">
              {{ submitting ? '评分中…' : '提交答案' }}
            </button>
            <RouterLink class="btn ghost" to="/train">跳过本题</RouterLink>
          </div>
        </div>

        <!-- 评分结果（选择题解析） -->
        <div v-else class="card result-card">
          <div class="score-head">
            <div class="score-num" :class="score.correct ? 'ok' : 'no'">
              {{ score.correct ? '✓' : '✕' }}
            </div>
            <div>
              <h3 style="margin-bottom: 2px">{{ score.correct ? '回答正确' : '回答错误' }}</h3>
              <div class="muted" style="font-size: 13px">
                <template v-if="score.correct">本题得分 {{ score.total }}</template>
                <template v-else>你选的是「{{ pickedText }}」，正确答案见下方</template>
              </div>
            </div>
            <span style="flex: 1"></span>
            <RouterLink class="btn primary sm" :to="`/train/report/${score.answerId}`">
              查看评分报告
            </RouterLink>
            <RouterLink class="btn ghost sm" to="/train">再练一题</RouterLink>
          </div>

          <div class="answer-line">
            <span class="answer-tag">正确答案</span>
            <b>{{ score.correctAnswer }}</b>
          </div>

          <div class="analysis">
            <h3 style="font-size: 15px; margin-bottom: 10px">
              <span class="analysis-ic">析</span> 答案解析
            </h3>
            <p class="analysis-body">{{ score.analysis }}</p>
          </div>

          <div class="ref">
            <h3 style="font-size: 15px; margin-bottom: 8px">原著对照</h3>
            <p class="muted" style="font-size: 13.5px">{{ score.refText }}</p>
          </div>
        </div>
      </section>

      <!-- 侧栏 -->
      <aside style="display: grid; gap: 16px; align-self: start">
        <div class="card">
          <h3 style="font-size: 15px; margin-bottom: 8px">审题提示</h3>
          <p class="muted" style="font-size: 13px">{{ question.hint }}</p>
        </div>

        <div class="card">
          <h3 style="font-size: 15px; margin-bottom: 8px">进度</h3>
          <div class="muted">
            {{ score ? '本题已完成' : '已答 0' }} · 本组：{{ question.nodeTitle }}
          </div>
          <div class="bar" style="margin-top: 10px">
            <div class="fill" :style="{ width: score ? '100%' : '6%' }" />
          </div>
        </div>

        <div class="card">
          <h3 style="font-size: 15px; margin-bottom: 8px">作答说明</h3>
          <p class="muted" style="font-size: 13px">
            {{ typeInstruction }}
          </p>
        </div>
      </aside>
    </div>
  </template>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import {
  submitAnswer,
  type AnswerScore,
  type PracticeQuestion
} from '@/api/train'

const route = useRoute()

const question = ref<PracticeQuestion | null>(null)
const score = ref<AnswerScore | null>(null)

/** 选中的选项 key（A/B/C/D） */
const picked = ref('')
const submitting = ref(false)
const submitError = ref('')

const TYPE_LABELS: Record<string, string> = {
  formula: '辨方题',
  herb: '组成题',
  node: '归章题',
  book: '归书题'
}
const typeLabel = computed(() =>
  TYPE_LABELS[question.value?.questionType || 'formula'] || '选择题'
)
const typeInstruction = computed(() => {
  switch (question.value?.questionType) {
    case 'herb': return '本题为单项选择。根据题干给出的方名，选出属于该方组成的一味药；提交后不可更改，会立即揭晓正确答案与解析。'
    case 'node': return '本题为单项选择。根据方名（及症象），判断该方在经典目录中属于哪一章节；提交后不可更改，会立即揭晓正确答案与解析。'
    case 'book': return '本题为单项选择。根据方名判断该方出自哪部经典；提交后不可更改，会立即揭晓正确答案与解析。'
    default: return '本题为单项选择。先读症象与舌脉，辨明证候后再选方；提交后不可更改，会立即揭晓正确答案与解析。'
  }
})

/** 选中选项对应的方名文本，用于结果区提示 */
const pickedText = computed(() => {
  if (!picked.value) return ''
  return question.value?.options?.find((o) => o.key === picked.value)?.text ?? ''
})

/* 计时：从进入页面开始 */
const seconds = ref(0)
let timer: number | undefined

const clock = computed(() => {
  const m = String(Math.floor(seconds.value / 60)).padStart(2, '0')
  const s = String(seconds.value % 60).padStart(2, '0')
  return `${m}:${s}`
})

async function submit() {
  if (!question.value || submitting.value) return
  if (!picked.value) {
    submitError.value = '请先选择一个答案'
    return
  }
  // 提交选中选项的方名文本；服务端按方名判分，前端拿不到答案索引
  const choice = question.value.options?.find((o) => o.key === picked.value)?.text
  if (!choice) {
    submitError.value = '选项无效，请重选题目'
    return
  }

  submitting.value = true
  submitError.value = ''
  try {
    score.value = await submitAnswer({
      sessionId: question.value.sessionId,
      choice
    })
  } catch (e) {
    submitError.value = e instanceof Error ? e.message : '评分失败，请稍后重试'
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  const raw = sessionStorage.getItem('hm_question')
  if (raw) {
    try {
      const q = JSON.parse(raw) as PracticeQuestion
      // URL 里的 sessionId 与缓存不一致（比如打开了别的题），以缓存为准但校验一下
      if (!route.params.sessionId || q.sessionId === route.params.sessionId) {
        question.value = q
      }
    } catch {
      question.value = null
    }
  }
  timer = window.setInterval(() => {
    seconds.value += 1
  }, 1000)
})

onUnmounted(() => {
  if (timer) window.clearInterval(timer)
})
</script>

<style scoped>
.title-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.qtype-badge {
  display: inline-block;
  padding: 4px 12px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 700;
  color: #fff;
  margin-bottom: 12px;
}
.qtype-badge.qt-formula { background: linear-gradient(135deg, #2c7ca9, #1b5479); }
.qtype-badge.qt-herb { background: linear-gradient(135deg, #7fa98e, #33563f); }
.qtype-badge.qt-node { background: linear-gradient(135deg, #c09a4e, #8a6828); }
.qtype-badge.qt-book { background: linear-gradient(135deg, #8b819c, #433c55); }
.given-box {
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--primary-soft);
  border: 1px solid rgba(31, 100, 145, 0.2);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.7;
  color: var(--primary-deep);
}

.stem-line {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--border);
  font-weight: 700;
  color: var(--primary-deep);
  font-size: 15px;
}

/* 单选题选项 */
.options {
  display: grid;
  gap: 10px;
}
.option {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 14px;
  text-align: left;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1.5px solid var(--border-strong);
  background: rgba(255, 255, 255, 0.55);
  cursor: pointer;
  transition: all 0.16s var(--ease);
}
.option:hover {
  border-color: var(--primary);
  background: rgba(255, 255, 255, 0.85);
  transform: translateY(-1px);
}
.option.picked {
  border-color: var(--primary);
  background: var(--primary-soft);
  box-shadow: 0 0 0 3px rgba(31, 100, 145, 0.14);
}
.opt-key {
  width: 34px;
  height: 34px;
  flex: none;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-weight: 800;
  font-size: 15px;
  color: var(--primary-deep);
  background: rgba(255, 255, 255, 0.9);
  border: 1px solid var(--border-strong);
}
.option.picked .opt-key {
  background: var(--primary);
  color: #fff;
  border-color: var(--primary);
}
.opt-text {
  flex: 1;
  font-size: 16px;
  font-weight: 600;
  color: var(--text);
}
.opt-check {
  color: var(--primary);
  font-size: 18px;
  width: 20px;
  text-align: center;
}

/* 结果区 */
.score-num.ok { background: var(--success-soft); color: #1E7A50; }
.score-num.no { background: var(--error-soft); color: #9A2F26; }
.answer-line {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 16px;
  margin-bottom: 16px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.6);
  border: 1px solid var(--border-strong);
}
.answer-line b {
  font-size: 18px;
  color: var(--primary-deep);
}
.answer-tag {
  font-size: 12px;
  font-weight: 700;
  color: #fff;
  background: var(--primary);
  padding: 3px 10px;
  border-radius: 999px;
}
.analysis {
  margin-bottom: 16px;
  padding: 16px 18px;
  border-radius: 14px;
  background: linear-gradient(120deg, rgba(31, 100, 145, 0.09), rgba(255, 255, 255, 0.5));
  border: 1px solid rgba(31, 100, 145, 0.16);
}
.analysis h3 { display: flex; align-items: center; gap: 8px; }
.analysis-ic {
  width: 26px;
  height: 26px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  font-size: 14px;
  font-family: 'Noto Serif SC', serif;
  color: #fff;
  background: linear-gradient(135deg, #2C7CA9, #1B5479);
}
.analysis-body {
  white-space: pre-line;
  line-height: 1.9;
  font-size: 14px;
  color: var(--text);
}

.score-head {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 18px;
}

.score-num {
  width: 64px;
  height: 64px;
  border-radius: 18px;
  display: grid;
  place-items: center;
  font-size: 26px;
  font-weight: 800;
  background: var(--primary-soft);
  color: var(--primary-deep);
}

.diffs {
  display: grid;
  gap: 12px;
  margin-bottom: 18px;
}

.dlabel {
  font-size: 12px;
  margin-bottom: 6px;
}

.chips {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.ref {
  border-top: 1px solid var(--line);
  padding-top: 14px;
}

.bar {
  height: 8px;
  background: var(--surface-2);
  border-radius: 8px;
  overflow: hidden;
}

.bar .fill {
  height: 100%;
  background: var(--primary);
  border-radius: 8px;
  transition: width 0.4s ease;
}

@media (max-width: 900px) {
  .grid[style*='300px'] {
    grid-template-columns: 1fr !important;
  }
}
</style>
