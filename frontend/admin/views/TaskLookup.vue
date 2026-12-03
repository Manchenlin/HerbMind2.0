<template>
  <div class="grid c2" style="align-items: start">
    <section class="card">
      <div class="card-h">
        <h2>按任务号查询</h2>
        <span class="sub">GET /admin/import-tasks/{id}</span>
      </div>
      <form class="filters" @submit.prevent="lookup">
        <div class="field" style="flex: 1">
          <label for="tid">任务标识 taskId</label>
          <input
            id="tid"
            v-model.trim="taskId"
            class="input mono"
            placeholder="如 02f4e7db-7f96-48be-a21d-c190481940a6"
          />
        </div>
        <button class="btn primary" type="submit" :disabled="!taskId">查询</button>
      </form>
      <div class="note mt">
        <span class="i">i</span>
        <div>
          后端<b>没有任务列表接口</b>，只能按 taskId 精确查。上传成功后会自动记到右侧「本机记录」里。
        </div>
      </div>
    </section>

    <section class="card">
      <div class="card-h">
        <h2>本机记录</h2>
        <span class="sub">仅存于本浏览器，不是后端数据</span>
        <span class="spacer"></span>
        <button v-if="recent.length" class="btn sm danger" type="button" @click="clearAll">清空</button>
      </div>

      <StateBlock :empty="!recent.length" empty-text="本机还没有导入记录，去「上传底本」导一本">
        <div class="tbl-wrap">
          <table class="tbl" style="min-width: 0">
            <thead>
              <tr>
                <th>任务</th>
                <th>状态</th>
                <th>时间</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="t in recent" :key="t.taskId">
                <td>
                  <div class="cell-main">{{ t.bookName || '未命名' }}</div>
                  <div class="cell-sub mono">{{ t.taskId }}</div>
                </td>
                <td><span class="badge" :class="toneOf(t.status)">{{ t.status }}</span></td>
                <td class="nowrap muted small">{{ fmtAgo(t.at) }}</td>
                <td class="nowrap">
                  <div class="btn-group">
                    <button class="btn sm" type="button" @click="open(t.taskId)">打开</button>
                    <button class="btn sm ghost" type="button" @click="removeOne(t.taskId)">移除</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </StateBlock>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import StateBlock from '../components/StateBlock.vue'
import { fmtAgo, toneOf } from '../lib/format'
import { forgetTask, readRecentTasks, type RecentTask } from '../lib/nav'
import { toastErr } from '../lib/toast'

const taskId = ref('')
const recent = ref<RecentTask[]>([])

function refresh() {
  recent.value = readRecentTasks()
}

function lookup() {
  if (!taskId.value) return
  open(taskId.value)
}

function open(id: string) {
  location.hash = `/task/${encodeURIComponent(id)}`
}

function removeOne(id: string) {
  forgetTask(id)
  refresh()
}

function clearAll() {
  localStorage.removeItem('hm_admin_recent_tasks')
  refresh()
  toastErr('已清空本机记录')
}

onMounted(refresh)
</script>
