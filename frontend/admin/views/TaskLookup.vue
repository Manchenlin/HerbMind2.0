<template>
  <section class="card">
    <div class="card-h">
      <h2>导入任务</h2>
      <span class="sub">GET /admin/import-tasks?status=&amp;bookId=&amp;page=&amp;size=</span>
      <span class="spacer"></span>
      <button class="btn sm" type="button" :disabled="loading" @click="load">刷新</button>
    </div>

    <form class="filters" @submit.prevent="applyFilter">
      <div class="field">
        <label for="st">状态</label>
        <select id="st" v-model="status" class="input" @change="applyFilter">
          <option value="">全部</option>
          <option v-for="s in STATUSES" :key="s" :value="s">{{ s }}</option>
        </select>
      </div>
      <div class="field">
        <label for="bid">书目 ID</label>
        <input id="bid" v-model.trim="bookId" class="input mono" placeholder="按书筛任务（可空）" />
      </div>
      <button class="btn primary" type="submit" :disabled="loading">查询</button>
    </form>

    <form class="filters" style="margin-top:10px" @submit.prevent="jump">
      <div class="field" style="flex:1">
        <label for="tid">按任务号直达</label>
        <input id="tid" v-model.trim="jumpId" class="input mono" placeholder="粘贴 taskId 直接打开详情" />
      </div>
      <button class="btn" type="submit" :disabled="!jumpId">打开</button>
    </form>

    <p v-if="loading" class="muted small mt">加载中…</p>
    <div v-else-if="error" class="note mt">
      <span class="i">!</span>
      <div>
        {{ error }}
        <button class="btn sm" type="button" style="margin-left:8px" @click="load">重试</button>
      </div>
    </div>

    <StateBlock v-else :empty="!rows.length" empty-text="还没有导入任务：到「导入任务」页选一本书上传底本即可">
      <div class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th>书目 / 任务</th>
              <th>来源</th>
              <th>状态</th>
              <th>进度</th>
              <th>创建时间</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="t in rows" :key="t.taskId">
              <td>
                <div class="cell-main">{{ t.bookName || '（书目已删除）' }}</div>
                <div class="cell-sub mono">{{ t.taskId }}</div>
              </td>
              <td class="nowrap">
                <span class="badge">{{ t.source }}</span>
                <div v-if="t.fileName" class="cell-sub mono">{{ t.fileName }}</div>
              </td>
              <td class="nowrap">
                <span class="badge" :class="toneOf(t.status)">{{ t.status }}</span>
                <div v-if="t.status === '失败' && t.errorKind" class="cell-sub">{{ t.errorKind }}</div>
                <div v-if="t.attemptCount > 1" class="cell-sub">第 {{ t.attemptCount }} 次</div>
              </td>
              <td class="nowrap">
                <template v-if="t.progressTotal > 0">{{ t.progressDone }} / {{ t.progressTotal }}</template>
                <span v-else class="muted">—</span>
              </td>
              <td class="nowrap muted small">
                {{ fmtTime(t.createdAt) }}
                <div class="cell-sub">{{ fmtAgo(t.createdAt) }}</div>
              </td>
              <td class="nowrap">
                <button class="btn sm" type="button" @click="open(t.taskId)">详情</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <Pager
        v-model:page="page"
        v-model:size="size"
        :total="total"
        :loading="loading"
        @update:page="load"
        @update:size="load"
      />
    </StateBlock>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import Pager from '../components/Pager.vue'
import StateBlock from '../components/StateBlock.vue'
import { listImportTasks, type ImportTaskRow, type TaskStatus } from '../api/admin'
import { fmtAgo, fmtTime, toneOf } from '../lib/format'

/** 状态筛选项与后端 `import_task.status` 的取值域一致 */
const STATUSES: TaskStatus[] = ['排队', '解析中', '切分中', '标注中', '质检中', '已完成', '失败', '已取消']

const status = ref<TaskStatus | ''>('')
const bookId = ref('')
const jumpId = ref('')

const rows = ref<ImportTaskRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const error = ref('')

async function load() {
  loading.value = true
  error.value = ''
  try {
    const res = await listImportTasks({
      status: status.value,
      bookId: bookId.value,
      page: page.value,
      size: size.value
    })
    rows.value = res.list
    total.value = res.total
  } catch (e) {
    error.value = (e as Error).message || '任务列表加载失败'
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function applyFilter() {
  page.value = 1
  load()
}

function jump() {
  if (!jumpId.value) return
  open(jumpId.value)
}

function open(id: string) {
  location.hash = `/task/${encodeURIComponent(id)}`
}

onMounted(load)
</script>
