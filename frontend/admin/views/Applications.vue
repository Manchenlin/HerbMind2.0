<template>
  <section class="card">
    <div class="card-h">
      <h2>申请队列</h2>
      <span class="sub">只返回内容检测通过的申请（待检的不可见）</span>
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
      :empty-text="status ? `没有「${status}」的申请` : '还没有书目申请'"
      @retry="load"
    >
      <template #empty>
        <div class="note" style="text-align: left; margin-top: 14px">
          <span class="i">i</span>
          <div>
            这里只有 <b>内容检测通过</b> 的申请。当前版本的内容安全适配器固定返回「待检」，
            所以申请会被一直挡在门外、队列长期为空 —— 这是后端的既定行为，不是页面没取到数据。
            演示建书请按接口文档 §5.4 直插 <code>book</code> 表，再走「上传底本」。
          </div>
        </div>
      </template>
      <div class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th>书名</th>
              <th>作者</th>
              <th>朝代 / 版本</th>
              <th>内容检测</th>
              <th>状态</th>
              <th>提交时间</th>
              <th style="width: 1%" class="nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="a in rows" :key="a.applicationId">
              <td>
                <div class="cell-main">{{ a.title }}</div>
                <div class="cell-sub mono">{{ a.applicationId }}</div>
              </td>
              <td>{{ a.author || '—' }}</td>
              <td>
                <div>{{ a.dynasty || '—' }}</div>
                <div class="cell-sub">{{ a.edition || '—' }}</div>
              </td>
              <td>
                <span class="badge" :class="toneOf(a.checkStatus)">{{ a.checkStatus }}</span>
              </td>
              <td>
                <span class="badge" :class="toneOf(a.status)">{{ a.status }}</span>
                <div v-if="a.rejectReason" class="cell-sub" :title="a.rejectReason">
                  {{ a.rejectReason.slice(0, 16) }}{{ a.rejectReason.length > 16 ? '…' : '' }}
                </div>
              </td>
              <td class="nowrap muted">
                <div>{{ fmtTime(a.submittedAt) }}</div>
                <div class="cell-sub">{{ fmtAgo(a.submittedAt) }}</div>
              </td>
              <td class="nowrap">
                <div class="btn-group">
                  <button class="btn sm" type="button" @click="openDetail(a)">详情</button>
                  <button
                    class="btn sm primary"
                    type="button"
                    :disabled="a.status !== '待审' || busyId === a.applicationId"
                    @click="doApprove(a)"
                  >
                    通过
                  </button>
                  <button
                    class="btn sm danger"
                    type="button"
                    :disabled="a.status !== '待审' || busyId === a.applicationId"
                    @click="openReject(a)"
                  >
                    驳回
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </StateBlock>

    <div v-if="blocked" class="note warn mt">
      <span class="i">!</span>
      <div>
        <b>通过被后端拦住了（3005）</b>：{{ blocked }}
        <div class="small" style="margin-top:4px">
          当前版本内容安全适配器固定返回「待检」，审核动作必然失败。建书请用接口文档 §5.4 的 SQL 直插
          <code>book</code>，再走「上传底本」。
        </div>
      </div>
    </div>
  </section>

  <!-- 详情 -->
  <Modal v-if="detail" title="申请详情" width="620px" @close="detail = null">
    <dl class="kv">
      <dt>申请标识</dt>
      <dd class="mono">{{ detail.applicationId }}</dd>
      <dt>申请人</dt>
      <dd class="mono">{{ detail.applicantId || '—' }}</dd>
      <dt>书名</dt>
      <dd>{{ detail.title }}</dd>
      <dt>作者 / 朝代</dt>
      <dd>{{ detail.author }} · {{ detail.dynasty || '—' }}</dd>
      <dt>版本</dt>
      <dd>{{ detail.edition || '—' }}</dd>
      <dt>内容检测</dt>
      <dd><span class="badge" :class="toneOf(detail.checkStatus)">{{ detail.checkStatus }}</span></dd>
      <dt>状态</dt>
      <dd>
        <span class="badge" :class="toneOf(detail.status)">{{ detail.status }}</span>
        <span v-if="detail.rejectReason" class="small muted" style="margin-left:8px">
          驳回理由：{{ detail.rejectReason }}
        </span>
      </dd>
      <dt>提交 / 审核</dt>
      <dd>{{ fmtTime(detail.submittedAt) }} / {{ fmtTime(detail.reviewedAt) }}</dd>
    </dl>
    <div class="sect">
      <h4>目录</h4>
      <div class="small" style="white-space: pre-wrap">{{ detail.catalog || '—' }}</div>
    </div>
    <div class="sect">
      <h4>用途说明</h4>
      <div class="small" style="white-space: pre-wrap">{{ detail.purpose || '—' }}</div>
    </div>
    <template #footer>
      <button class="btn" type="button" @click="detail = null">关闭</button>
    </template>
  </Modal>

  <!-- 驳回 -->
  <Modal v-if="rejecting" title="驳回申请" width="520px" @close="closeReject">
    <div class="note">
      <span class="i">i</span>
      <div>驳回理由是必填项（后端 1001），会原样展示给申请人。</div>
    </div>
    <div class="field">
      <label>书名</label>
      <input class="input" :value="rejecting.title" disabled />
    </div>
    <div class="field">
      <label for="reason">驳回理由 <span style="color: var(--err)">*</span></label>
      <textarea
        id="reason"
        v-model="reason"
        class="textarea"
        rows="3"
        maxlength="200"
        placeholder="如：版本信息不完整，请补充出版年与影印来源"
      ></textarea>
      <div class="hint">{{ reason.length }} / 200</div>
    </div>
    <template #footer>
      <button class="btn" type="button" @click="closeReject">取消</button>
      <button class="btn danger" type="button" :disabled="!reason.trim() || submitting" @click="doReject">
        {{ submitting ? '提交中…' : '确认驳回' }}
      </button>
    </template>
  </Modal>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import Modal from '../components/Modal.vue'
import StateBlock from '../components/StateBlock.vue'
import {
  approveApplication,
  listApplications,
  rejectApplication,
  type ApplicationStatus,
  type BookApplication
} from '../api/admin'
import { ApiError, ERR } from '../api/client'
import { fmtAgo, fmtTime, toneOf } from '../lib/format'
import { toastErr, toastOk } from '../lib/toast'

const TABS: { label: string; value: ApplicationStatus | '' }[] = [
  { label: '全部', value: '' },
  { label: '待审', value: '待审' },
  { label: '通过', value: '通过' },
  { label: '驳回', value: '驳回' }
]

const status = ref<ApplicationStatus | ''>('待审')
const rows = ref<BookApplication[]>([])
const loading = ref(false)
const error = ref('')
const traceId = ref('')
const busyId = ref('')
const blocked = ref('')

const detail = ref<BookApplication | null>(null)
const rejecting = ref<BookApplication | null>(null)
const reason = ref('')
const submitting = ref(false)

async function load() {
  loading.value = true
  error.value = ''
  traceId.value = ''
  try {
    rows.value = await listApplications(status.value)
  } catch (e) {
    const err = e as ApiError
    error.value = err.message
    traceId.value = err.traceId || ''
    rows.value = []
  } finally {
    loading.value = false
  }
}

function switchStatus(v: ApplicationStatus | '') {
  status.value = v
  blocked.value = ''
  void load()
}

function openDetail(a: BookApplication) {
  detail.value = a
}

async function doApprove(a: BookApplication) {
  busyId.value = a.applicationId
  blocked.value = ''
  try {
    const res = await approveApplication(a.applicationId)
    toastOk(`已通过，已建书目 ${res.bookId}（${res.bookStatus}）`)
    await load()
  } catch (e) {
    const err = e as ApiError
    if (err.code === ERR.BAD_STATE) {
      blocked.value = err.message
    } else if (err.code === ERR.PARAM) {
      toastErr(`申请资料不全：${err.message}`)
    } else {
      toastErr(err.message)
    }
  } finally {
    busyId.value = ''
  }
}

function openReject(a: BookApplication) {
  rejecting.value = a
  reason.value = ''
}

function closeReject() {
  rejecting.value = null
  reason.value = ''
}

async function doReject() {
  const target = rejecting.value
  if (!target) return
  submitting.value = true
  try {
    await rejectApplication(target.applicationId, reason.value.trim())
    toastOk('已驳回')
    closeReject()
    await load()
  } catch (e) {
    const err = e as ApiError
    if (err.code === ERR.BAD_STATE) blocked.value = err.message
    toastErr(err.message)
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>
