<template>
  <div class="grid c4" style="margin-bottom: 18px">
    <div class="stat tone-review">
      <span class="ico" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M9 3.5h6a1 1 0 0 1 1 1v1.5H8V4.5a1 1 0 0 1 1-1Z" />
          <path d="M8 6H6.2A1.7 1.7 0 0 0 4.5 7.7v11.6A1.7 1.7 0 0 0 6.2 21h11.6a1.7 1.7 0 0 0 1.7-1.7V7.7A1.7 1.7 0 0 0 17.8 6H16" />
          <path d="m9 13.2 2 2 4-4.2" />
        </svg>
      </span>
      <div class="k">待审申请</div>
      <div class="v">{{ counts.pending }}<small>条</small></div>
      <div class="f">仅统计内容检测通过的申请</div>
    </div>
    <div class="stat tone-import">
      <span class="ico" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 15.5V4" />
          <path d="m8 8 4-4 4 4" />
          <path d="M4 15v3.3A1.7 1.7 0 0 0 5.7 20h12.6a1.7 1.7 0 0 0 1.7-1.7V15" />
        </svg>
      </span>
      <div class="k">待导入书目</div>
      <div class="v">{{ counts.toImport }}<small>本</small></div>
      <div class="f">审核通过后进入此状态</div>
    </div>
    <div class="stat tone-live">
      <span class="ico" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M4 5.6A1.6 1.6 0 0 1 5.6 4H10v16H5.6A1.6 1.6 0 0 1 4 18.4V5.6Z" />
          <path d="M10 4h8.4A1.6 1.6 0 0 1 20 5.6v12.8a1.6 1.6 0 0 1-1.6 1.6H10" />
          <path d="M13.2 9h3.4" />
        </svg>
      </span>
      <div class="k">已入库书目</div>
      <div class="v">{{ counts.imported }}<small>本</small></div>
      <div class="f">学习者端可读到的书</div>
    </div>
    <div class="stat tone-audit">
      <span class="ico" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="12" cy="12" r="8.6" />
          <path d="M12 7.4V12l3.2 1.9" />
        </svg>
      </span>
      <div class="k">审计日志</div>
      <div class="v">{{ counts.audit }}<small>条</small></div>
      <div class="f">含导入、修正、治理动作</div>
    </div>
  </div>

  <div class="grid c2">
    <!-- 待审申请 -->
    <section class="card">
      <div class="card-h">
        <h2>待审申请</h2>
        <span class="sub">approve / reject</span>
        <span class="spacer"></span>
        <button class="btn sm" type="button" @click="go('/applications')">全部 →</button>
      </div>
      <StateBlock
        :loading="loading"
        :error="error"
        :empty="!pending.length"
        empty-text="没有待审申请"
        @retry="load"
      >
        <div class="tbl-wrap">
          <table class="tbl">
            <thead>
              <tr>
                <th>书名</th>
                <th>作者 / 版本</th>
                <th>提交时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="a in pending.slice(0, 5)" :key="a.applicationId">
                <td>
                  <div class="cell-main">{{ a.title }}</div>
                  <div class="cell-sub mono">{{ shortId(a.applicationId) }}</div>
                </td>
                <td>
                  <div>{{ a.author }}</div>
                  <div class="cell-sub">{{ a.dynasty || '—' }} · {{ a.edition || '—' }}</div>
                </td>
                <td class="nowrap muted">{{ fmtAgo(a.submittedAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </StateBlock>
    </section>

    <!-- 待导入书目 -->
    <section class="card">
      <div class="card-h">
        <h2>待导入书目</h2>
        <span class="sub">上传底本 → 七项门禁</span>
        <span class="spacer"></span>
        <button class="btn sm" type="button" @click="go('/books')">全部 →</button>
      </div>
      <StateBlock
        :loading="loading"
        :error="error"
        :empty="!toImport.length"
        empty-text="没有待导入的书"
        @retry="load"
      >
        <div class="tbl-wrap">
          <table class="tbl">
            <thead>
              <tr>
                <th>书名</th>
                <th>状态</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="b in toImport.slice(0, 5)" :key="b.bookId">
                <td>
                  <div class="cell-main">{{ b.name }}</div>
                  <div class="cell-sub">{{ b.author || '—' }} · {{ b.edition || '—' }}</div>
                </td>
                <td><span class="badge warn">{{ b.status }}</span></td>
                <td class="nowrap">
                  <button class="btn ghost sm" type="button" @click="go('/import')">去导入</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </StateBlock>
    </section>
  </div>

  <!-- 最近审计 -->
  <section class="card">
    <div class="card-h">
      <h2>最近操作</h2>
      <span class="sub">GET /admin/audit-logs</span>
      <span class="spacer"></span>
      <button class="btn sm" type="button" @click="go('/audit')">审计查询 →</button>
    </div>
    <StateBlock
      :loading="loading"
      :error="error"
      :empty="!recent.length"
      empty-text="还没有审计记录"
      @retry="load"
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
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in recent" :key="l.logId">
              <td class="nowrap muted">{{ fmtTime(l.createdAt) }}</td>
              <td class="nowrap">{{ l.actorAccount || l.actorId || '—' }}</td>
              <td><span class="badge brand">{{ l.action }}</span></td>
              <td class="nowrap muted">
                {{ l.targetType || '—' }}
                <span v-if="l.targetId" class="mono small"> {{ shortId(l.targetId) }}</span>
              </td>
              <td>{{ l.resultSummary }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </StateBlock>
  </section>

  <div class="note warn" style="margin-top: 16px">
    <span class="i">!</span>
    <div>
      <b>本版本后端的两个硬限制</b>（不是前端漏做）：
      <div>1. 内容安全适配器固定返回「待检」，<code>approve</code> / <code>reject</code> 都会被 <code>3005</code> 拦住；建书要用文档 §5.4 的 SQL。</div>
      <div>2. 没有「导入任务列表」接口，只能按 <code>taskId</code> 查；「任务详情」页的「本机记录」只是补位。</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import StateBlock from '../components/StateBlock.vue'
import {
  listApplications,
  listAuditLogs,
  listBooks,
  type AdminBook,
  type BookApplication,
  type AuditLog
} from '../api/admin'
import { ApiError } from '../api/client'
import { fmtAgo, fmtTime } from '../lib/format'

const loading = ref(true)
const error = ref('')
const traceId = ref('')

const pending = ref<BookApplication[]>([])
const toImport = ref<AdminBook[]>([])
const recent = ref<AuditLog[]>([])
const counts = reactive({ pending: 0, toImport: 0, imported: 0, audit: 0 })

function go(path: string) {
  location.hash = path
}

function shortId(id: string | null | undefined): string {
  if (!id) return ''
  return id.length > 12 ? `${id.slice(0, 8)}…` : id
}

async function load() {
  loading.value = true
  error.value = ''
  traceId.value = ''
  try {
    const [apps, books, logs] = await Promise.all([
      listApplications(''),
      listBooks(''),
      listAuditLogs({ page: 1, size: 5 })
    ])
    pending.value = apps.filter((a) => a.status === '待审')
    counts.pending = pending.value.length
    toImport.value = books.filter((b) => b.status === '待导入')
    counts.toImport = toImport.value.length
    counts.imported = books.filter((b) => b.status === '已入库').length
    recent.value = logs.list
    counts.audit = logs.total
  } catch (e) {
    const err = e as ApiError
    error.value = err.message || '加载失败'
    traceId.value = err.traceId || ''
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>
