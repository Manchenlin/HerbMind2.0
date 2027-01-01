<template>
  <div style="display: grid; gap: 16px">
    <section v-if="editing" class="card">
      <div class="card-h">
        <h2>{{ editing.id ? '编辑题目' : '新增题目' }}</h2>
        <span class="sub">
          {{ editing.id ? '仅题库题且无人作答时可改；改完会重算去重指纹' : '新增题挂所选书目，不写正文单元' }}
        </span>
        <span class="spacer"></span>
        <button class="btn ghost sm" type="button" @click="cancelEdit">取消</button>
      </div>

      <div class="grid" style="grid-template-columns: 1fr 1fr; gap: 12px">
        <div class="field">
          <label>题型</label>
          <select v-model="editing.type" class="select">
            <option v-for="t in TYPES" :key="t" :value="t">{{ t }}</option>
          </select>
        </div>
        <div class="field">
          <label>所属书目</label>
          <select v-model="editing.bookId" class="select">
            <option value="">请选择已入库书目</option>
            <option v-for="b in books" :key="b.bookId" :value="b.bookId">{{ b.name }}</option>
          </select>
        </div>
      </div>

      <div class="field">
        <label>题干</label>
        <textarea v-model="editing.stem" class="input" rows="2" placeholder="如：太阳病，头痛，发热，汗出，恶风，宜用何方？"></textarea>
      </div>

      <div class="field">
        <label>选项（2～8 个，A 起连续编号）</label>
        <div v-for="(option, index) in editing.options" :key="index" class="row" style="gap: 8px; margin-bottom: 8px">
          <span class="badge" style="width: 32px; text-align: center">{{ option.id }}</span>
          <input v-model="option.text" class="input" style="flex: 1" :placeholder="`选项 ${option.id}`" />
          <button class="btn ghost sm" type="button" :disabled="editing.options.length <= 2" @click="removeOption(index)">删除</button>
        </div>
        <button class="btn sm" type="button" :disabled="editing.options.length >= 8" @click="addOption">加一个选项</button>
      </div>

      <div class="field">
        <label>正确答案</label>
        <select v-model="editing.answerKey" class="select" style="max-width: 160px">
          <option value="">请选择</option>
          <option v-for="option in editing.options" :key="option.id" :value="option.id">{{ option.id }}</option>
        </select>
      </div>

      <button class="btn primary" type="button" :disabled="saving" @click="submitEdit">
        {{ saving ? '保存中…' : editing.id ? '保存修改' : '新增' }}
      </button>
      <p v-if="editError" class="err" style="margin-top: 10px">{{ editError }}</p>
    </section>

    <section class="card">
      <div class="card-h">
        <h2>题目管理</h2>
        <span class="sub">共 {{ total }} 道；生成题与导入题都在这里</span>
        <span class="spacer"></span>
        <button class="btn primary sm" type="button" @click="startCreate">新增题目</button>
      </div>

      <div class="row wrap" style="gap: 10px; align-items: flex-end; margin-bottom: 12px">
        <div class="field" style="margin: 0; min-width: 200px">
          <label>书名</label>
          <select v-model="query.bookId" class="select" @change="reload">
            <option value="">全部</option>
            <option v-for="b in books" :key="b.bookId" :value="b.bookId">{{ b.name }}</option>
          </select>
        </div>
        <div class="field" style="margin: 0">
          <label>题型</label>
          <select v-model="query.type" class="select" @change="reload">
            <option value="">全部</option>
            <option v-for="t in TYPES" :key="t" :value="t">{{ t }}</option>
          </select>
        </div>
        <div class="field" style="margin: 0">
          <label>状态</label>
          <select v-model="query.status" class="select" @change="reload">
            <option value="">全部</option>
            <option value="有效">有效</option>
            <option value="已下架">已下架</option>
          </select>
        </div>
        <div class="field" style="margin: 0; flex: 1; min-width: 200px">
          <label>题干关键词</label>
          <input v-model="query.q" class="input" placeholder="如：桂枝汤" @keyup.enter="reload" />
        </div>
        <button class="btn sm" type="button" @click="reload">查询</button>
      </div>

      <div v-if="!loading && !rows.length" class="note">
        <span class="i">i</span>
        <div>这个筛选条件下没有题目。导入题在「内容导入 · 题目导入」，生成题会在练习时自动产生。</div>
      </div>

      <div v-else class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th style="width: 92px">题型</th>
              <th>题干</th>
              <th style="width: 180px">书目</th>
              <th style="width: 70px">来源</th>
              <th style="width: 70px">作答</th>
              <th style="width: 80px">状态</th>
              <th style="width: 190px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.questionId">
              <td>{{ row.type }}</td>
              <td :title="row.stem">{{ truncate(row.stem, 48) }}</td>
              <td>{{ row.bookName || '—' }}</td>
              <td>{{ row.origin }}</td>
              <td>{{ row.attemptCount }}</td>
              <td>
                <span class="badge" :class="row.status === '有效' ? 'ok' : 'warn'">{{ row.status }}</span>
              </td>
              <td>
                <div class="row" style="gap: 6px">
                  <button
                    v-if="row.editable"
                    class="btn ghost sm"
                    type="button"
                    @click="startEdit(row)"
                  >编辑</button>
                  <button
                    v-if="row.status === '有效'"
                    class="btn ghost sm"
                    type="button"
                    @click="doInvalidate(row)"
                  >下架</button>
                  <button v-else class="btn ghost sm" type="button" @click="doRestore(row)">恢复</button>
                  <button class="btn danger sm" type="button" @click="doDelete(row)">删除</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div class="row" style="justify-content: flex-end; gap: 8px; margin-top: 12px">
        <button class="btn sm" type="button" :disabled="query.page <= 1" @click="turn(-1)">上一页</button>
        <span class="small muted">第 {{ query.page }} / {{ totalPages }} 页</span>
        <button class="btn sm" type="button" :disabled="query.page >= totalPages" @click="turn(1)">下一页</button>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  createQuestion,
  deleteQuestion,
  invalidateQuestion,
  listBooks,
  listQuestions,
  restoreQuestion,
  updateQuestion,
  type AdminBook,
  type AdminQuestion,
  type QuestionType
} from '../api/admin'
import { ApiError } from '../api/client'
import { toastErr, toastOk } from '../lib/toast'

const TYPES: QuestionType[] = ['选择题', '组成匹配', '类方比较']
const LETTERS = 'ABCDEFGH'

const books = ref<AdminBook[]>([])
const rows = ref<AdminQuestion[]>([])
const total = ref(0)
const loading = ref(false)
const query = reactive({
  bookId: '',
  type: '' as QuestionType | '',
  status: '' as '' | '有效' | '已下架',
  q: '',
  page: 1,
  size: 20
})
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / query.size)))

interface EditingState {
  id: string | null
  type: QuestionType
  bookId: string
  stem: string
  options: { id: string; text: string }[]
  answerKey: string
}
const editing = ref<EditingState | null>(null)
const saving = ref(false)
const editError = ref('')

async function loadBooks() {
  try {
    books.value = await listBooks('已入库')
  } catch (e) {
    toastErr(e instanceof Error ? e.message : '加载书目失败')
  }
}

async function reload() {
  query.page = query.page || 1
  loading.value = true
  try {
    const page = await listQuestions({ ...query })
    rows.value = page.list
    total.value = page.total
  } catch (e) {
    toastErr(e instanceof Error ? e.message : '查询失败')
  } finally {
    loading.value = false
  }
}

function turn(delta: number) {
  query.page = Math.min(totalPages.value, Math.max(1, query.page + delta))
  reload()
}

function startCreate() {
  editing.value = {
    id: null,
    type: '选择题',
    bookId: query.bookId || '',
    stem: '',
    options: [
      { id: 'A', text: '' },
      { id: 'B', text: '' },
      { id: 'C', text: '' },
      { id: 'D', text: '' }
    ],
    answerKey: ''
  }
  editError.value = ''
}

function startEdit(row: AdminQuestion) {
  editing.value = {
    id: row.questionId,
    type: row.type,
    bookId: row.bookId || '',
    stem: row.stem,
    options: row.options.map((option) => ({ id: option.id, text: option.text })),
    answerKey: row.answerKey
  }
  editError.value = ''
}

function cancelEdit() {
  editing.value = null
  editError.value = ''
}

function addOption() {
  if (!editing.value) return
  const next = LETTERS[editing.value.options.length]
  if (!next) return
  editing.value.options.push({ id: next, text: '' })
}

function removeOption(index: number) {
  if (!editing.value) return
  editing.value.options.splice(index, 1)
  editing.value.options.forEach((option, i) => (option.id = LETTERS[i]))
  if (!editing.value.options.some((option) => option.id === editing.value?.answerKey)) {
    editing.value.answerKey = ''
  }
}

async function submitEdit() {
  if (!editing.value) return
  editError.value = ''
  if (!editing.value.bookId) { editError.value = '请选择所属书目'; return }
  if (!editing.value.stem.trim()) { editError.value = '请输入题干'; return }
  if (!editing.value.answerKey) { editError.value = '请选择正确答案'; return }
  saving.value = true
  try {
    const payload = {
      type: editing.value.type,
      bookId: editing.value.bookId,
      stem: editing.value.stem.trim(),
      options: editing.value.options,
      answerKey: editing.value.answerKey
    }
    if (editing.value.id) {
      await updateQuestion(editing.value.id, payload)
      toastOk('已保存修改（去重指纹已重算）')
    } else {
      await createQuestion(payload)
      toastOk('题目已新增')
    }
    editing.value = null
    await reload()
  } catch (e) {
    editError.value = e instanceof ApiError ? e.message : e instanceof Error ? e.message : '保存失败'
  } finally {
    saving.value = false
  }
}

async function doInvalidate(row: AdminQuestion) {
  try {
    await invalidateQuestion(row.questionId)
    toastOk('已下架：练习不再出这道题，复习与错题本也不再显示')
    await reload()
  } catch (e) {
    toastErr(e instanceof Error ? e.message : '下架失败')
  }
}

async function doRestore(row: AdminQuestion) {
  try {
    await restoreQuestion(row.questionId)
    toastOk('已恢复为有效')
    await reload()
  } catch (e) {
    toastErr(e instanceof Error ? e.message : '恢复失败')
  }
}

async function doDelete(row: AdminQuestion) {
  try {
    const result = await deleteQuestion(row.questionId)
    if (result.action === '已下架') toastOk(result.reason || '已有作答记录，已改为下架')
    else toastOk('已删除')
    await reload()
  } catch (e) {
    toastErr(e instanceof Error ? e.message : '删除失败')
  }
}

function truncate(text: string, limit: number) {
  return text.length > limit ? `${text.slice(0, limit)}…` : text
}

onMounted(async () => {
  await loadBooks()
  await reload()
})
</script>
