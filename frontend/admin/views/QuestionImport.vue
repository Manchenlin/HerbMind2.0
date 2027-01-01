<template>
  <div class="grid" style="grid-template-columns: minmax(0, 1fr) 340px; align-items: start">
    <div style="display: grid; gap: 16px; min-width: 0">
      <!-- 结果 -->
      <section v-if="result" class="card" style="border-color: var(--ok-line)">
        <div class="card-h" style="margin-bottom: 10px">
          <h2>
            <span class="badge ok" style="margin-right: 8px">已导入</span>
            {{ result.bookTitle }}
          </h2>
          <span class="spacer"></span>
          <button class="btn ghost sm" type="button" @click="reset">再导一份</button>
        </div>

        <dl class="kv">
          <dt>入库题目</dt>
          <dd>{{ result.success }} 题</dd>
          <dt>重复跳过</dt>
          <dd>{{ result.skipped }} 题（同一道题已在库里）</dd>
          <dt>分题型</dt>
          <dd>
            <span v-for="(count, type) in result.byType" :key="type" class="badge" style="margin-right: 6px">
              {{ type }} {{ count }}
            </span>
          </dd>
        </dl>

        <div v-if="result.missingTypes.length" class="note warn mt">
          <span class="i">!</span>
          <div>
            <b>这份文件里没有下面这些题型</b>
            <ul style="margin: 6px 0 0; padding-left: 18px">
              <li v-for="m in result.missingTypes" :key="m.type">{{ m.type }}：{{ m.reason }}</li>
            </ul>
            <div class="small" style="margin-top: 6px">
              如果确实有这类题目，多半是整理时没有归到对应小节，回到提示词那一步重来一遍。
            </div>
          </div>
        </div>

        <div v-if="result.failed.length" class="mt">
          <h3 style="margin: 0 0 8px; font-size: 14px">跳过的题目（{{ result.failed.length }} 条）</h3>
          <div class="tbl-wrap">
            <table class="tbl">
              <thead>
                <tr>
                  <th style="width: 90px">题型</th>
                  <th style="width: 80px">题号</th>
                  <th>原因</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(f, i) in result.failed" :key="i">
                  <td>{{ f.type }}</td>
                  <td>第 {{ f.index }} 题</td>
                  <td style="color: var(--err)">{{ f.reason }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="small muted" style="margin-top: 8px">
            跳过的题不改库：把 md 里对应那题修好（补答案、补选项、去剂量）再导一次即可，已入库的题会按重复跳过。
          </div>
        </div>
      </section>

      <!-- 表单 -->
      <form v-else class="card" @submit.prevent="submit">
        <div class="card-h">
          <h2>导入题目</h2>
          <span class="sub">POST /admin/questions/import（multipart）</span>
        </div>

        <div class="field">
          <label for="qb">题目所属书目 <span style="color: var(--err)">*</span></label>
          <select id="qb" v-model="bookId" class="select" :disabled="loadingBooks || importing">
            <option value="">
              {{ loadingBooks ? '加载书目…' : books.length ? '请选择已入库书目' : '没有已入库的书目' }}
            </option>
            <option v-for="b in books" :key="b.bookId" :value="b.bookId">
              {{ b.name }} · {{ b.author || '佚名' }} · {{ b.edition || '未标版本' }}
            </option>
          </select>
          <div class="hint" style="display: flex; gap: 8px; align-items: center; flex-wrap: wrap">
            <span>只列「已入库」的书。题目不入正文，书目只用于分类与回显。</span>
            <button class="btn xs" type="button" :disabled="loadingBooks" @click="loadBooks">刷新书目</button>
          </div>
        </div>

        <div class="field">
          <label>要导入的题型</label>
          <div class="row wrap" style="gap: 14px">
            <label v-for="t in ALL_TYPES" :key="t" class="row" style="gap: 6px; align-items: center">
              <input v-model="types" type="checkbox" :value="t" />
              <span>{{ t }}</span>
            </label>
          </div>
          <div class="hint">默认三种都导；只勾一种时，文件里其余题型的小节会被忽略。</div>
        </div>

        <div class="field">
          <label for="qf">题目文件（.md） <span style="color: var(--err)">*</span></label>
          <input
            id="qf"
            ref="fileInput"
            type="file"
            accept=".md,.markdown,.txt,text/markdown"
            class="input"
            :disabled="importing"
            @change="pickFile"
          />
          <div class="hint">
            按约定的分节格式整理（三种题型各一个一级标题，题内是「题干／选项A…／答案」）。模板与提示词在右侧。
          </div>
        </div>

        <button class="btn primary" type="submit" :disabled="importing || !file || !bookId || !types.length">
          <span v-if="importing" class="spinner"></span>
          {{ importing ? '导入中…' : '开始导入' }}
        </button>
        <p v-if="error" class="err" style="margin-top: 10px">{{ error }}</p>
      </form>
    </div>

    <!-- 提示词与模板 -->
    <section class="card">
      <div class="card-h">
        <h2>整理提示词</h2>
        <span class="sub">把题目资料交给外部 AI 整理成规定格式</span>
      </div>
      <p class="small muted" style="margin: 0 0 12px; line-height: 1.7">
        提示词只做格式规范化：不重新出题、不改题意、题型按内容归到三种之一；
        资料里没有的题型会在末尾列出原因，导入时也会提示你。
      </p>
      <div class="row wrap" style="gap: 8px; align-items: center">
        <span class="small muted">复制指令到</span>
        <button
          v-for="p in QUESTION_PLATFORMS"
          :key="p.key"
          class="copy-link"
          type="button"
          @click="copyPrompt(p)"
        >复制 {{ p.name }} 指令</button>
      </div>
      <div class="row wrap" style="gap: 8px; margin-top: 12px">
        <button class="btn sm" type="button" @click="downloadTemplate">下载 md 模板</button>
      </div>
      <div class="hint" style="margin-top: 10px">
        模板是空壳，人工照填也能过导入校验；用 AI 整理时把它粘在提示词末尾当参照也行。
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { importQuestions, listBooks, type AdminBook, type QuestionImportResult } from '../api/admin'
import { ApiError } from '../api/client'
import { QUESTION_PLATFORMS, QUESTION_TEMPLATE, questionPromptOf } from '../lib/question-skill'
import { toastErr, toastOk } from '../lib/toast'

const ALL_TYPES = ['选择题', '组成匹配', '类方比较']

const books = ref<AdminBook[]>([])
const loadingBooks = ref(false)
const bookId = ref('')
const types = ref<string[]>([...ALL_TYPES])
const file = ref<File | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)
const importing = ref(false)
const error = ref('')
const result = ref<QuestionImportResult | null>(null)

async function loadBooks() {
  loadingBooks.value = true
  try {
    books.value = await listBooks('已入库')
  } catch (e) {
    toastErr(e instanceof Error ? e.message : '加载书目失败')
  } finally {
    loadingBooks.value = false
  }
}

function pickFile(event: Event) {
  const input = event.target as HTMLInputElement
  file.value = input.files && input.files.length ? input.files[0] : null
}

async function submit() {
  error.value = ''
  if (!bookId.value) {
    error.value = '请选择题目所属书目'
    return
  }
  if (!types.value.length) {
    error.value = '至少选一种题型'
    return
  }
  if (!file.value) {
    error.value = '请选择要导入的题目文件'
    return
  }
  importing.value = true
  try {
    result.value = await importQuestions(bookId.value, types.value, file.value)
    toastOk(`导入完成：入库 ${result.value.success} 题，跳过 ${result.value.skipped} 题`)
  } catch (e) {
    if (e instanceof ApiError) error.value = e.message
    else error.value = e instanceof Error ? e.message : '导入失败'
  } finally {
    importing.value = false
  }
}

function reset() {
  result.value = null
  file.value = null
  error.value = ''
  if (fileInput.value) fileInput.value.value = ''
}

async function copyPrompt(platform: (typeof QUESTION_PLATFORMS)[number]) {
  const text = questionPromptOf(platform)
  try {
    await navigator.clipboard.writeText(text)
    toastOk(`已复制「${platform.name}」题目整理指令，粘贴后把题目资料附在末尾`)
  } catch {
    toastErr('浏览器不允许直接写剪贴板，请手动选中指令文字复制')
  }
}

function downloadTemplate() {
  const blob = new Blob([QUESTION_TEMPLATE], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = 'herbmind-题目导入模板.md'
  link.click()
  URL.revokeObjectURL(url)
}

onMounted(loadBooks)
</script>
