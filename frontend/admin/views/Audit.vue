<template>
  <section class="card">
    <div class="card-h">
      <h2>审计查询</h2>
      <span class="sub">GET /admin/audit-logs · 多条件同时满足才命中</span>
      <span class="spacer"></span>
      <button class="btn sm" type="button" :disabled="loading" @click="load(1)">
        <span v-if="loading" class="spinner"></span> 刷新
      </button>
    </div>

    <form class="filters mb" @submit.prevent="load(1)">
      <div class="field" style="width: 160px">
        <label for="actor">操作人 ID</label>
        <input id="actor" v-model.trim="filters.actorId" class="input mono" placeholder="可空" />
      </div>
      <div class="field" style="width: 190px">
        <label for="action">动作</label>
        <input
          id="action"
          v-model.trim="filters.action"
          class="input mono"
          list="actions"
          placeholder="如 IMPORT_CREATE"
        />
        <datalist id="actions">
          <option v-for="a in ACTIONS" :key="a" :value="a" />
        </datalist>
      </div>
      <div class="field" style="width: 150px">
        <label for="tt">对象类型</label>
        <input id="tt" v-model.trim="filters.targetType" class="input mono" placeholder="如 book" />
      </div>
      <div class="field" style="width: 170px">
        <label for="ti">对象 ID</label>
        <input id="ti" v-model.trim="filters.targetId" class="input mono" placeholder="可空" />
      </div>
      <div class="field" style="width: 205px">
        <label for="from">起始时间</label>
        <input id="from" v-model="filters.from" class="input" type="datetime-local" />
      </div>
      <div class="field" style="width: 205px">
        <label for="to">截止时间</label>
        <input id="to" v-model="filters.to" class="input" type="datetime-local" />
      </div>
      <button class="btn primary" type="submit" :disabled="loading">查询</button>
      <button class="btn" type="button" :disabled="loading" @click="reset">清空</button>
    </form>

    <StateBlock
      :loading="loading"
      :error="error"
      :trace-id="traceId"
      :empty="!page.list.length"
      empty-text="没有符合条件的审计记录"
      @retry="load(pageNo)"
    >
      <div class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th>时间</th>
              <th>操作人</th>
              <th>动作</th>
              <th>对象</th>
              <th>结果</th>
              <th style="width: 1%"></th>
            </tr>
          </thead>
          <tbody>
            <template v-for="l in page.list" :key="l.logId">
              <tr>
                <td class="nowrap">
                  <div>{{ fmtTime(l.createdAt) }}</div>
                  <div class="cell-sub">{{ fmtAgo(l.createdAt) }}</div>
                </td>
                <td class="nowrap">
                  <div>{{ l.actorAccount || '—' }}</div>
                  <div class="cell-sub mono">{{ shortId(l.actorId) }}</div>
                </td>
                <td><span class="badge brand mono">{{ l.action }}</span></td>
                <td class="nowrap">
                  <div>{{ l.targetType || '—' }}</div>
                  <div class="cell-sub mono">{{ shortId(l.targetId) }}</div>
                </td>
                <td>{{ l.resultSummary }}</td>
                <td class="nowrap">
                  <button
                    v-if="l.detail"
                    class="btn xs"
                    type="button"
                    @click="toggle(l.logId)"
                  >
                    {{ expanded === l.logId ? '收起' : '明细' }}
                  </button>
                  <span v-else class="muted small">—</span>
                </td>
              </tr>
              <tr v-if="expanded === l.logId && l.detail">
                <td colspan="6" style="background: var(--panel-2)">
                  <pre
                    class="mono"
                    style="margin: 0; white-space: pre-wrap; word-break: break-word; font-size: 12px; line-height: 1.6"
                  >{{ prettyJson(l.detail) }}</pre>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </StateBlock>

    <Pager v-model:page="pageNo" v-model:size="pageSize" :total="page.total" :loading="loading" @update:page="load" />

    <div class="note mt">
      <span class="i">i</span>
      <div>
        <code>from</code> / <code>to</code> 必须带时区（格式错返回 <code>1001</code>，起点晚于终点也返回 <code>1001</code>）。
        这里把本地时间转成了 <code>+08:00</code> 偏移再发送。
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import Pager from '../components/Pager.vue'
import StateBlock from '../components/StateBlock.vue'
import { listAuditLogs, type AuditLog, type Page } from '../api/admin'
import { ApiError } from '../api/client'
import { fmtAgo, fmtTime, prettyJson } from '../lib/format'

const ACTIONS = [
  'IMPORT_CREATE',
  'IMPORT_RETRY',
  'UNIT_CORRECTION',
  'GAP_STATUS_CHANGE',
  'CONFLICT_STATUS_CHANGE',
  'LEARNING_RECORD_DELETE',
  '书目申请驳回'
]

const filters = reactive({
  actorId: '',
  action: '',
  targetType: '',
  targetId: '',
  from: '',
  to: ''
})

const pageNo = ref(1)
const pageSize = ref(20)
const page = ref<Page<AuditLog>>({ list: [], total: 0, page: 1, size: 20 })
const loading = ref(false)
const error = ref('')
const traceId = ref('')
const expanded = ref('')

function shortId(id: string | null): string {
  if (!id) return '—'
  return id.length > 12 ? `${id.slice(0, 8)}…` : id
}

/** datetime-local（本地时间）→ 带时区偏移的 ISO-8601 */
function toLocalIso(v: string): string | undefined {
  if (!v) return undefined
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return undefined
  const p = (n: number) => String(n).padStart(2, '0')
  const off = -d.getTimezoneOffset()
  const sign = off >= 0 ? '+' : '-'
  return (
    `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}` +
    `T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}` +
    `${sign}${p(Math.floor(Math.abs(off) / 60))}:${p(Math.abs(off) % 60)}`
  )
}

async function load(p = 1) {
  loading.value = true
  error.value = ''
  traceId.value = ''
  expanded.value = ''
  try {
    const res = await listAuditLogs({
      actorId: filters.actorId || undefined,
      action: filters.action || undefined,
      targetType: filters.targetType || undefined,
      targetId: filters.targetId || undefined,
      from: toLocalIso(filters.from),
      to: toLocalIso(filters.to),
      page: p,
      size: pageSize.value
    })
    page.value = res
    pageNo.value = res.page
  } catch (e) {
    const err = e as ApiError
    error.value = err.message
    traceId.value = err.traceId || ''
    page.value = { list: [], total: 0, page: 1, size: pageSize.value }
  } finally {
    loading.value = false
  }
}

function reset() {
  filters.actorId = ''
  filters.action = ''
  filters.targetType = ''
  filters.targetId = ''
  filters.from = ''
  filters.to = ''
  void load(1)
}

function toggle(id: string) {
  expanded.value = expanded.value === id ? '' : id
}

onMounted(() => load(1))
</script>
