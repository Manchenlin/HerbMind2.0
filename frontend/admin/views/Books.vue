<template>
  <section class="card">
    <div class="card-h">
      <h2>书目列表</h2>
      <span class="sub">GET /admin/books</span>
      <span class="spacer"></span>
      <button class="btn sm" type="button" :disabled="loading" @click="load">
        <span v-if="loading" class="spinner"></span> 刷新
      </button>
    </div>

    <div class="tabs">
      <button
        v-for="t in TABS"
        :key="t.value"
        type="button"
        :class="{ on: status === t.value }"
        @click="switchStatus(t.value)"
      >
        {{ t.label }}
      </button>
    </div>

    <StateBlock
      :loading="loading"
      :error="error"
      :trace-id="traceId"
      :empty="!rows.length"
      :empty-text="status ? `没有「${status}」的书目` : '书库还是空的，先去审核申请或按文档 §5.4 直插书目'"
      @retry="load"
    >
      <div class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th>书名</th>
              <th>作者 / 朝代</th>
              <th>版本</th>
              <th>状态</th>
              <th>建库时间</th>
              <th style="width: 1%" class="nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="b in rows" :key="b.bookId">
              <td>
                <div class="cell-main">{{ b.name }}</div>
                <div class="cell-sub mono">{{ b.bookId }}</div>
              </td>
              <td>
                <div>{{ b.author || '—' }}</div>
                <div class="cell-sub">{{ b.dynasty || '—' }}</div>
              </td>
              <td>{{ b.edition || '—' }}</td>
              <td><span class="badge" :class="toneOf(b.status)">{{ b.status }}</span></td>
              <td class="nowrap muted">{{ fmtTime(b.createdAt) }}</td>
              <td class="nowrap">
                <div class="btn-group">
                  <button
                    class="btn sm primary"
                    type="button"
                    :disabled="b.status !== '待导入'"
                    :title="b.status !== '待导入' ? '只有「待导入」状态可以上传底本' : ''"
                    @click="goImport(b.bookId)"
                  >
                    去导入
                  </button>
                  <button class="btn sm ghost" type="button" @click="copyId(b.bookId)">复制 ID</button>
                  <button
                    v-if="b.status === '已入库'"
                    class="btn sm danger"
                    type="button"
                    @click="openDelete(b)"
                  >
                    删除
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </StateBlock>

    <div class="note mt">
      <span class="i">i</span>
      <div>
        换底本必须<b>新建一本待导入的书</b>：同一本书已有单元或已有导入任务时，
        <code>POST /import-tasks</code> 会返回 <code>3005</code>。这是后端的状态约束，不是前端限制。
        真要下架，用「已入库」行的<b>删除</b>：内容与任务一起清掉，词表与审计保留。
      </div>
    </div>

    <!-- 删除书目：3 秒倒计时防误点；取消在右（红），删除在左（灰） -->
    <Modal v-if="deleteTarget" title="删除书目" width="560px" @close="closeDelete">
      <div class="note err">
        <span class="i">!</span>
        <div>
          将<b>永久删除</b>《{{ deleteTarget.name }}》的全部内容：章节、原文单元、方剂与组成、
          生成过的题目、导入任务，以及用户收藏与笔记里指向这些内容的记录。删除后无法恢复。
          词表与审计日志保留。
        </div>
      </div>
      <dl class="kv">
        <dt>书名</dt>
        <dd>{{ deleteTarget.name }}</dd>
        <dt>作者 / 朝代</dt>
        <dd>{{ deleteTarget.author || '—' }}{{ deleteTarget.dynasty ? ` · ${deleteTarget.dynasty}` : '' }}</dd>
        <dt>版本</dt>
        <dd>{{ deleteTarget.edition || '—' }}</dd>
        <dt>bookId</dt>
        <dd class="mono small">{{ deleteTarget.bookId }}</dd>
      </dl>
      <div v-if="deleteError" class="note err">
        <span class="i">!</span>
        <div>{{ deleteError }}</div>
      </div>
      <template #footer>
        <button
          class="btn"
          type="button"
          :disabled="deleteCountdown > 0 || deleting"
          @click="doDelete"
        >
          {{ deleting ? '删除中…' : deleteCountdown > 0 ? `删除（${deleteCountdown}s）` : '删除' }}
        </button>
        <button class="btn danger" type="button" @click="closeDelete">取消</button>
      </template>
    </Modal>
  </section>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import StateBlock from '../components/StateBlock.vue'
import Modal from '../components/Modal.vue'
import { deleteBook, listBooks, type AdminBook, type BookStatus } from '../api/admin'
import { ApiError } from '../api/client'
import { fmtTime, toneOf } from '../lib/format'
import { importTargetBookId } from '../lib/nav'
import { toast, toastErr, toastOk } from '../lib/toast'

const TABS: { label: string; value: BookStatus | '' }[] = [
  { label: '全部', value: '' },
  { label: '待导入', value: '待导入' },
  { label: '已入库', value: '已入库' },
  { label: '已停用', value: '已停用' }
]

const status = ref<BookStatus | ''>('')
const rows = ref<AdminBook[]>([])
const loading = ref(false)
const error = ref('')
const traceId = ref('')

async function load() {
  loading.value = true
  error.value = ''
  traceId.value = ''
  try {
    rows.value = await listBooks(status.value)
  } catch (e) {
    const err = e as ApiError
    error.value = err.message
    traceId.value = err.traceId || ''
    rows.value = []
  } finally {
    loading.value = false
  }
}

function switchStatus(v: BookStatus | '') {
  status.value = v
  void load()
}

function goImport(bookId: string) {
  importTargetBookId.value = bookId
  location.hash = '/import'
}

async function copyId(id: string) {
  try {
    await navigator.clipboard.writeText(id)
    toastOk('已复制 bookId')
  } catch {
    toastErr('复制失败，请手动选择')
    toast(id)
  }
}

/* ---------- 删除书目（FR-820）：3 秒倒计时，防手滑 ---------- */
const DELETE_COUNTDOWN = 3
const deleteTarget = ref<AdminBook | null>(null)
const deleteCountdown = ref(0)
const deleting = ref(false)
const deleteError = ref('')
let countdownTimer: number | undefined

function openDelete(book: AdminBook) {
  deleteTarget.value = book
  deleteError.value = ''
  deleting.value = false
  deleteCountdown.value = DELETE_COUNTDOWN
  window.clearInterval(countdownTimer)
  countdownTimer = window.setInterval(() => {
    deleteCountdown.value -= 1
    if (deleteCountdown.value <= 0) {
      window.clearInterval(countdownTimer)
      countdownTimer = undefined
      deleteCountdown.value = 0
    }
  }, 1000)
}

function closeDelete() {
  window.clearInterval(countdownTimer)
  countdownTimer = undefined
  deleteTarget.value = null
  deleteCountdown.value = 0
  deleteError.value = ''
}

async function doDelete() {
  const target = deleteTarget.value
  if (!target || deleteCountdown.value > 0 || deleting.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    const res = await deleteBook(target.bookId)
    const d = res.deleted
    toastOk(
      `已删除《${res.bookName}》：${d.units} 条单元、${d.formulas} 个方剂、${d.tasks} 个任务，` +
        `清理收藏 ${d.favorites} 条、笔记 ${d.notes} 条`
    )
    closeDelete()
    void load()
  } catch (e) {
    const err = e as ApiError
    // 3005＝状态不允许（这本书还有未收尾的导入任务）
    deleteError.value = err.code === 3005 ? `当前不允许删除：${err.message}` : err.message
  } finally {
    deleting.value = false
  }
}

onBeforeUnmount(() => window.clearInterval(countdownTimer))

onMounted(load)
</script>
