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
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import StateBlock from '../components/StateBlock.vue'
import { listBooks, type AdminBook, type BookStatus } from '../api/admin'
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

onMounted(load)
</script>
