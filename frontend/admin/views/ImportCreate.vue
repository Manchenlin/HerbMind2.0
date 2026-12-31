<template>
  <div class="grid" style="grid-template-columns: minmax(0, 1fr) 320px; align-items: start">
    <div style="display: grid; gap: 16px; min-width: 0">
      <!-- 结果 -->
      <section v-if="result" class="card" style="border-color: var(--ok-line)">
        <div class="card-h" style="margin-bottom: 10px">
          <h2>
            <span class="badge ok" style="margin-right: 8px">{{ result.status }}</span>
            已提交，后台导入中
          </h2>
          <span class="spacer"></span>
          <span v-if="result.idempotent" class="badge warn">幂等返回</span>
        </div>

        <div v-if="result.idempotent" class="note warn" style="margin-bottom: 12px">
          <span class="i">!</span>
          <div>同一本书、同一份文件重复提交，后端返回的是<b>原任务</b>，没有重新解析。</div>
        </div>

        <dl class="kv">
          <dt>任务标识</dt>
          <dd class="mono">{{ result.taskId }}</dd>
          <dt>耗时</dt>
          <dd>{{ elapsed }} 秒（上传耗时；解析与写库在后台进行）</dd>
        </dl>

        <div class="row wrap mt">
          <button class="btn primary" type="button" @click="openTask(result.taskId)">查看导入报告</button>
          <button class="btn" type="button" @click="openTask(result.taskId, 'review')">去校对</button>
          <button class="btn ghost" type="button" @click="reset">再导一本</button>
        </div>
      </section>

      <!-- 表单 -->
      <form v-else class="card" @submit.prevent="submit">
        <div class="card-h">
          <h2>选择书目与底本</h2>
          <span class="sub">POST /admin/import-tasks（multipart）</span>
        </div>

        <!-- 两条来路：直接上传一本新书（不经过书目申请），或选已有的待导入书目（D-104） -->
        <div class="row wrap mb" style="gap: 8px">
          <button
            class="btn sm"
            :class="{ primary: mode === 'new' }"
            type="button"
            @click="mode = 'new'"
          >直接上传新书</button>
          <button
            class="btn sm"
            :class="{ primary: mode === 'existing' }"
            type="button"
            @click="mode = 'existing'"
          >选已有待导入书目</button>
          <span class="small muted">新书会先建为「待导入」再入队，不需要用户先提申请</span>
        </div>

        <div v-if="mode === 'new'" class="mb">
          <div class="row wrap" style="gap: 8px">
            <input v-model="draftBook.title" class="input" style="max-width: 190px" placeholder="书名（必填）" />
            <input v-model="draftBook.author" class="input" style="max-width: 120px" placeholder="作者（必填）" />
            <input v-model="draftBook.dynasty" class="input" style="max-width: 110px" placeholder="朝代（可空）" />
            <input v-model="draftBook.edition" class="input" style="max-width: 170px" placeholder="版本（必填）" />
          </div>
          <div class="hint" style="margin-top: 6px">
            书目元数据与用户端申请书目一致：书名、作者、版本必填，朝代可空。
          </div>
        </div>

        <div v-else class="field mb">
          <label for="book">目标书目 <span style="color: var(--err)">*</span></label>
          <select id="book" v-model="bookId" class="select" :disabled="submitting || loadingBooks">
            <option value="">
              {{ loadingBooks ? '加载书目…' : books.length ? '请选择待导入书目' : '没有待导入的书目' }}
            </option>
            <option v-for="b in books" :key="b.bookId" :value="b.bookId">
              {{ b.name }} · {{ b.author || '佚名' }} · {{ b.edition || '未标版本' }}
            </option>
          </select>
          <div class="hint" style="display: flex; gap: 8px; align-items: center; flex-wrap: wrap">
            <span>只列「待导入」状态的书。已入库的书要换底本，必须先新建一本待导入的书。</span>
            <button class="btn xs" type="button" :disabled="loadingBooks" @click="loadBooks">
              刷新书目
            </button>
          </div>
        </div>

        <!-- 没有待导入书目：本页直接补录一本，不再要求去执行 SQL -->
        <div v-if="mode === 'existing' && !loadingBooks && !books.length" class="note warn mb">
          <span class="i">!</span>
          <div style="min-width: 0">
            <b>库里没有「待导入」的书目</b>，先建一本再上传底本。
            <div class="row wrap" style="gap: 8px; margin: 10px 0 6px">
              <input
                v-model="draft.name"
                class="input"
                style="max-width: 170px"
                placeholder="书名（必填）"
              />
              <input
                v-model="draft.author"
                class="input"
                style="max-width: 110px"
                placeholder="作者（必填）"
              />
              <input
                v-model="draft.edition"
                class="input"
                style="max-width: 150px"
                placeholder="版本（必填）"
              />
              <button class="btn primary sm" type="button" :disabled="creating" @click="createBook">
                <span v-if="creating" class="spinner"></span>
                {{ creating ? '创建中…' : '新建待导入书目' }}
              </button>
            </div>
            <div class="small" style="margin-top: 4px">
              申请审核链在内容安全适配器接入前会被 3005 挡住（D-083），所以这里直接补录、不经过申请。
              也可以手工执行 SQL：
              <pre
                class="mono"
                style="margin: 8px 0; padding: 9px 11px; background: #fff; border: 1px solid #f2e0bd; border-radius: 7px; white-space: pre-wrap; word-break: break-all; font-size: 12px"
              >{{ CREATE_BOOK_SQL }}</pre>
              <button class="btn xs" type="button" @click="copySql">复制 SQL</button>
            </div>
          </div>
        </div>

        <!-- 文件 -->
        <div
          v-if="!file"
          class="drop mb"
          :class="{ over: dragOver }"
          role="button"
          tabindex="0"
          @click="pick"
          @keydown.enter.prevent="pick"
          @dragover.prevent="dragOver = true"
          @dragleave.prevent="dragOver = false"
          @drop.prevent="onDrop"
        >
          <div class="ic">⬆</div>
          <div class="d1">拖拽底本到此处，或点击选择文件</div>
          <div class="d2">支持 .md（推荐）/ .docx / .txt，单文件 ≤ 50MB</div>
        </div>

        <div v-else class="file-picked mb">
          <span class="badge brand">{{ ext.toUpperCase() }}</span>
          <div style="flex: 1; min-width: 0">
            <div class="cell-main" style="overflow: hidden; text-overflow: ellipsis; white-space: nowrap">
              {{ file.name }}
            </div>
            <div class="cell-sub">{{ fmtSize(file.size) }}</div>
          </div>
          <button class="btn sm" type="button" :disabled="submitting" @click="clearFile">换一个</button>
        </div>

        <input ref="fileInput" type="file" accept=".md,.markdown,.docx,.txt" style="display: none" @change="onPick" />

        <div v-if="submitting" style="margin-top: 4px">
          <div class="row" style="justify-content: space-between; margin-bottom: 6px">
            <span class="small muted">
              正在上传，已用时 <b class="mono">{{ elapsed }}</b> 秒 —— 上传完成后后台自动导入，可离开本页
            </span>
          </div>
          <div class="bar indet"><i></i></div>
          <div class="hint" style="margin-top: 6px">
            提交后立即返回任务号，进度在「任务详情」里看（每 2 秒自动刷新）。
          </div>
        </div>

        <div v-if="error" class="note err mt">
          <span class="i">!</span>
          <div>
            {{ error }}
            <div v-if="errorHint" class="small" style="margin-top: 4px">{{ errorHint }}</div>
            <div v-if="failedTaskId" class="small" style="margin-top: 8px">
              任务已保留为失败：<span class="mono">{{ failedTaskId }}</span>
              <button class="btn xs" type="button" style="margin-left: 8px" @click="openTask(failedTaskId)">
                查看并可重试
              </button>
            </div>
          </div>
        </div>

        <div class="row mt">
          <button
            class="btn primary"
            type="submit"
            :disabled="!canSubmit"
            :title="submitHint"
          >
            <span v-if="submitting" class="spinner"></span>
            {{ submitting ? '导入中…' : '开始导入' }}
          </button>
          <span class="small muted">{{ submitHint }}</span>
        </div>
      </form>
    </div>

    <!-- 右侧说明 -->
    <aside style="display: grid; gap: 14px; align-self: start">
      <div class="card">
        <h3 style="font-size: 14px; margin: 0 0 10px">导入会跑什么</h3>
        <div class="small" style="display: grid; gap: 7px; color: var(--ink-2)">
          <div>① 解析 md / docx / txt → 切分单元</div>
          <div>② 建章节树（md 由 # 定级；docx 走标题规则表）</div>
          <div>③ 性质预标（原文 / 注释 / 论述 / 医案）</div>
          <div>④ 实体抽取（方名、药味，依赖词表）</div>
          <div>⑤ 出处回填、碰撞检测</div>
          <div>⑥ 七项门禁 → 通过才入库</div>
        </div>
      </div>
      <div class="card">
        <h3 style="font-size: 14px; margin: 0 0 8px">常见错误</h3>
        <div class="small" style="display: grid; gap: 8px; color: var(--ink-2)">
          <div><code>1001</code> 文件为空 / 格式不对 / 超过 50MB</div>
          <div><code>3001</code> 书目不存在</div>
          <div><code>3005</code> 书已入库、已有任务，或质检未通过（msg 带缺项）</div>
          <div><code>5001</code> 导入环节异常，任务保留为失败，可重试</div>
        </div>
      </div>
      <div class="card">
        <h3 style="font-size: 14px; margin: 0 0 8px">词表提示</h3>
        <p class="small muted" style="margin: 0">
          实体抽取依赖 <code>vocab/vocab.csv</code>。词表为空时方名全部进「实体未匹配」队列，
          <code>vocabMatchRate=0</code>，组成匹配题与类方比较没有数据。
        </p>
      </div>
    </aside>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  createBook as createAdminBook,
  createImportTask,
  listBooks,
  type AdminBook,
  type CreateTaskResult
} from '../api/admin'
import { ApiError, ERR } from '../api/client'
import { fmtSize } from '../lib/format'
import { importTargetBookId, rememberTask } from '../lib/nav'
import { toastErr, toastOk } from '../lib/toast'

const MAX = 50 * 1024 * 1024

/** 后端没有建书接口，这是文档 §5.4 给的唯一联调路径 */
const CREATE_BOOK_SQL =
  "INSERT INTO book (id, name, author, dynasty, edition, status)\n" +
  "VALUES (gen_random_uuid()::text, '伤寒论讲义', '示例作者', '清', '影印本', '待导入');"

async function copySql() {
  try {
    await navigator.clipboard.writeText(CREATE_BOOK_SQL)
    toastOk('SQL 已复制')
  } catch {
    toastErr('复制失败，请手动选择')
  }
}

const books = ref<AdminBook[]>([])
const loadingBooks = ref(false)
const bookId = ref('')

/** 没有待导入书目时，直接在本页补录一本（POST /admin/books，接入期端点） */
const draft = reactive({ name: '', author: '', edition: '' })
const creating = ref(false)

/** 上传来路：new = 现场建书并导入（D-104）；existing = 选一本待导入书目 */
const mode = ref<'new' | 'existing'>('new')
const draftBook = reactive({ title: '', author: '', dynasty: '', edition: '' })

const fileInput = ref<HTMLInputElement | null>(null)
const file = ref<File | null>(null)
const dragOver = ref(false)
const ext = computed(() => (file.value ? (file.value.name.split('.').pop() || '').toLowerCase() : ''))

const canSubmit = computed(() => {
  if (submitting.value || !file.value) return false
  if (mode.value === 'new') {
    return Boolean(draftBook.title.trim() && draftBook.author.trim() && draftBook.edition.trim())
  }
  return Boolean(bookId.value)
})

const submitHint = computed(() => {
  if (!file.value) return '请选择底本文件'
  if (mode.value === 'new') {
    if (!draftBook.title.trim() || !draftBook.author.trim() || !draftBook.edition.trim()) {
      return '书名、作者、版本都要填'
    }
    return '会先建一本「待导入」书目，再入队导入'
  }
  if (!books.value.length) return '先新建一本「待导入」书目'
  if (!bookId.value) return '请选择目标书目'
  return '导入成功后书会自动变为「已入库」'
})

const submitting = ref(false)
const elapsed = ref(0)
const result = ref<CreateTaskResult | null>(null)
const error = ref('')
const errorHint = ref('')
const failedTaskId = ref('')

let tick = 0

function fmtElapsed(from: number) {
  return ((Date.now() - from) / 1000).toFixed(1)
}

async function loadBooks() {
  loadingBooks.value = true
  try {
    books.value = await listBooks('待导入')
    if (importTargetBookId.value && books.value.some((b) => b.bookId === importTargetBookId.value)) {
      bookId.value = importTargetBookId.value
      // 从「书目管理」带书过来，说明是要给这本书导底本，切回选书模式
      mode.value = 'existing'
    } else if (books.value.length === 1 && mode.value === 'existing') {
      bookId.value = books.value[0].bookId
    }
    importTargetBookId.value = ''
  } catch (e) {
    toastErr((e as ApiError).message)
  } finally {
    loadingBooks.value = false
  }
}

function pick() {
  fileInput.value?.click()
}

/** 补录一本待导入书目，成功后刷新列表并自动选中 */
async function createBook() {
  const name = draft.name.trim()
  const author = draft.author.trim()
  const edition = draft.edition.trim()
  if (!name || !author || !edition) {
    toastErr('书名、作者、版本都要填')
    return
  }
  creating.value = true
  try {
    const book = await createAdminBook({ name, author, edition })
    draft.name = ''
    draft.author = ''
    draft.edition = ''
    toastOk(`已新建《${book.name}》，可以上传底本了`)
    await loadBooks()
    bookId.value = book.bookId
  } catch (e) {
    toastErr((e as ApiError).message)
  } finally {
    creating.value = false
  }
}

function accept(f: File) {
  const lower = f.name.toLowerCase()
  if (!lower.endsWith('.md') && !lower.endsWith('.markdown')
    && !lower.endsWith('.docx') && !lower.endsWith('.txt')) {
    toastErr('只支持 .md / .docx / .txt')
    return
  }
  if (f.size > MAX) {
    toastErr(`文件 ${fmtSize(f.size)} 超过 50MB 上限`)
    return
  }
  if (f.size === 0) {
    toastErr('文件是空的')
    return
  }
  file.value = f
}

function onPick(e: Event) {
  const f = (e.target as HTMLInputElement).files?.[0]
  if (f) accept(f)
  ;(e.target as HTMLInputElement).value = ''
}

function onDrop(e: DragEvent) {
  dragOver.value = false
  const f = e.dataTransfer?.files?.[0]
  if (f) accept(f)
}

function clearFile() {
  file.value = null
}

function reset() {
  result.value = null
  error.value = ''
  errorHint.value = ''
  failedTaskId.value = ''
  file.value = null
  void loadBooks()
}

async function submit() {
  if (!canSubmit.value || submitting.value) return
  submitting.value = true
  error.value = ''
  errorHint.value = ''
  failedTaskId.value = ''
  const started = Date.now()
  elapsed.value = 0
  tick = window.setInterval(() => {
    elapsed.value = Number(fmtElapsed(started))
  }, 100)

  try {
    const target =
      mode.value === 'new'
        ? {
            title: draftBook.title.trim(),
            author: draftBook.author.trim(),
            dynasty: draftBook.dynasty.trim() || undefined,
            edition: draftBook.edition.trim()
          }
        : bookId.value
    const res = await createImportTask(target, file.value as File)
    result.value = res
    elapsed.value = Number(fmtElapsed(started))
    // 现场建书时后端回传 bookId，拿它当书名只能取用户填的标题
    const bookName =
      mode.value === 'new'
        ? draftBook.title.trim()
        : books.value.find((b) => b.bookId === bookId.value)?.name || ''
    rememberTask({
      taskId: res.taskId,
      bookName,
      status: res.status,
      at: new Date().toISOString()
    })
    toastOk(
      res.idempotent
        ? '已存在相同任务，返回原任务'
        : mode.value === 'new'
          ? `已建《${bookName}》并提交，正在后台导入`
          : '已提交，正在后台导入'
    )
  } catch (e) {
    const err = e as ApiError
    error.value = err.message || '导入失败'
    // 5001 时后端把任务保留为失败，但响应里不带 taskId，只能提示用户去任务页按书目找
    const tid = (err as ApiError & { taskId?: string }).taskId
    if (tid) failedTaskId.value = tid
    if (err.code === ERR.BAD_STATE) {
      errorHint.value = '书已入库 / 已有导入任务 / 质检未通过。质检未通过时 msg 会带缺项，先修底本再新建书目重导。'
    } else if (err.code === ERR.PARAM) {
      // 1001 有两种来路：文件本身不合格，或"直接上传新书"时元数据没填全，提示要分开说
      errorHint.value =
        mode.value === 'new'
          ? '检查文件格式（.md/.docx/.txt）、是否为空、是否超过 50MB；同时书名、作者、版本必须填写，朝代可空。'
          : '检查文件格式（.md/.docx/.txt）、是否为空、是否超过 50MB。'
    } else if (err.code === ERR.NOT_FOUND) {
      errorHint.value = '书目已被删除，刷新列表后重选。'
    } else if (err.code === ERR.INTERNAL) {
      errorHint.value = '导入环节异常。到「任务详情」页用任务号查看，失败任务可原地重试。'
    }
    toastErr(error.value)
  } finally {
    window.clearInterval(tick)
    submitting.value = false
  }
}

function openTask(taskId: string, tab?: string) {
  location.hash = tab ? `/task/${taskId}?tab=${tab}` : `/task/${taskId}`
}

onMounted(loadBooks)
onBeforeUnmount(() => window.clearInterval(tick))
</script>
