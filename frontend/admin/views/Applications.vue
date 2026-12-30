<template>
  <section class="card">
    <div class="card-h">
      <h2>申请队列</h2>
      <span class="sub">含「待检」申请：内容安全适配器未接入，需勾选人工核验后放行</span>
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
      <div class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th>书名</th>
              <th>作者</th>
              <th>朝代 / 版本</th>
              <th>底本</th>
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
                <template v-if="a.fileName">
                  <div class="cell-main" :title="a.fileName">{{ a.fileName }}</div>
                  <div class="cell-sub">{{ fmtSize(a.fileSize) }}</div>
                </template>
                <span v-else class="muted small">未携带</span>
              </td>
              <td>
                <span class="badge" :class="toneOf(a.checkStatus)">{{ checkLabel(a.checkStatus) }}</span>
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
                    @click="openApprove(a)"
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
        <b>审核被后端拦住了（3005）</b>：{{ blocked }}
      </div>
    </div>
  </section>

  <!-- 转换助手：申请原文 docx → md 的外部 AI 指令（FR-823） -->
  <section class="card" style="margin-top: 16px">
    <div class="card-h">
      <h2>转换助手</h2>
      <span class="sub">docx → md：只加 # 定级，一个字不改</span>
    </div>
    <p class="small" style="margin: 0 0 12px; color: var(--text-2); line-height: 1.7">
      导入以 md 为主线：Word 底本的标题样式常被清掉，层级只能靠正则猜。把申请原文交给外部 AI 转成 md，
      再回申请详情点「用自己的文件导入」。系统会逐字核对汉字序列，转换时改没改字一查就知道。
    </p>
    <div class="row wrap" style="gap: 10px; align-items: center">
      <button class="btn sm" type="button" @click="downloadSkillPack">下载采集技能包</button>
      <span class="small muted">复制指令到</span>
      <button
        v-for="p in PLATFORMS"
        :key="p.key"
        class="copy-link"
        type="button"
        @click="copyPrompt(p)"
      >复制 {{ p.name }} 指令</button>
    </div>
    <div class="small muted" style="margin-top: 10px; line-height: 1.7">
      指令里写明 md 规矩（只加 #、不改字、组成行单独成行、不要表格与说明文字）。
      粘贴后把书籍原文附在末尾发送即可；技能包另含一份转换前后的自检清单。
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
      <dd>
        <span class="badge" :class="toneOf(detail.checkStatus)">{{ checkLabel(detail.checkStatus) }}</span>
      </dd>
      <dt>状态</dt>
      <dd>
        <span class="badge" :class="toneOf(detail.status)">{{ detail.status }}</span>
        <span v-if="detail.rejectReason" class="small muted" style="margin-left: 8px">
          驳回理由：{{ detail.rejectReason }}
        </span>
      </dd>
      <dt>提交 / 审核</dt>
      <dd>{{ fmtTime(detail.submittedAt) }} / {{ fmtTime(detail.reviewedAt) }}</dd>
    </dl>
    <div class="sect">
      <h4>底本文件</h4>
      <div v-if="detail.fileName" class="small">
        <div>{{ detail.fileName }}（{{ fmtSize(detail.fileSize) }}）</div>
        <div class="muted">上传于 {{ fmtTime(detail.fileUploadedAt) }} · sha256 {{ sha8(detail.fileSha256) }}…</div>
        <button class="btn sm" type="button" style="margin-top: 6px" @click="downloadFile(detail)">
          下载书籍原文
        </button>
      </div>
      <div v-else class="small muted">
        该申请未携带书籍原文（迁移前提交的历史申请）。通过后请到「导入任务」页用自己上传的文件导入。
      </div>
    </div>
    <div class="sect">
      <h4>目录</h4>
      <div class="small" style="white-space: pre-wrap">{{ detail.catalog || '—' }}</div>
    </div>
    <div class="sect">
      <h4>用途说明</h4>
      <div class="small" style="white-space: pre-wrap">{{ detail.purpose || '—' }}</div>
    </div>
    <div v-if="detail.status === '通过'" class="sect">
      <h4>导入</h4>
      <div class="small muted">
        审核已通过。默认用申请携带的书籍原文导入；也可以用自己的文件，申请原文不会被覆盖或删除。
      </div>
      <div class="row wrap" style="margin-top: 8px">
        <button
          class="btn sm primary"
          type="button"
          :disabled="importing || !detail.fileName"
          @click="importWithFile(detail)"
        >
          {{ importing ? '提交中…' : '用申请原文导入' }}
        </button>
        <button class="btn sm" type="button" :disabled="importing" @click="pickOwnFile">
          用自己的文件导入
        </button>
      </div>
      <input ref="ownFileInput" type="file" accept=".md,.markdown,.docx,.txt" style="display: none" @change="onOwnFile" />
    </div>
    <template #footer>
      <button class="btn" type="button" @click="detail = null">关闭</button>
    </template>
  </Modal>

  <!-- 通过 -->
  <Modal v-if="approving" title="通过申请" width="560px" @close="closeApprove">
    <dl class="kv">
      <dt>书名</dt>
      <dd>{{ approving.title }}</dd>
      <dt>底本</dt>
      <dd>{{ approving.fileName || '未携带（通过后需手工上传）' }}</dd>
    </dl>

    <div v-if="approving.checkStatus !== '通过'" class="note warn">
      <span class="i">!</span>
      <div>
        <b>内容未检测（需人工核验）</b>
        <div class="small" style="margin-top: 4px">
          检测适配器未接入，系统没有对这本申请做过内容安全检测。请人工看过后再通过，
          核验动作会写进审计；申请记录的检测结论仍保留「待检」，不会伪装成「已检测」。
        </div>
      </div>
    </div>

    <label v-if="approving.checkStatus !== '通过'" class="check">
      <input v-model="manualConfirmed" type="checkbox" />
      我已人工核验该申请的内容与书籍原文
    </label>

    <label class="check" :class="{ off: !approving.fileName }">
      <input v-model="importNow" type="checkbox" :disabled="!approving.fileName" />
      通过后立即用申请携带的书籍原文导入（可选）
    </label>
    <div v-if="!approving.fileName" class="hint">该申请没有书籍原文，只能先建书，之后到「导入任务」页手工导入。</div>
    <div v-else-if="!importNow" class="hint">
      不勾选：只建「待导入」书目。之后可在本申请详情点「用申请原文导入」，或到「导入任务」页用自己的文件导入；进度与重试在「任务详情」页。
    </div>

    <template #footer>
      <button class="btn" type="button" @click="closeApprove">取消</button>
      <button
        class="btn primary"
        type="button"
        :disabled="submitting || (approving.checkStatus !== '通过' && !manualConfirmed)"
        @click="doApprove"
      >
        {{ submitting ? '提交中…' : importNow ? '通过并导入' : '通过' }}
      </button>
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
    <label v-if="rejecting.checkStatus !== '通过'" class="check">
      <input v-model="manualConfirmed" type="checkbox" />
      我已人工核验该申请的内容与书籍原文
    </label>
    <template #footer>
      <button class="btn" type="button" @click="closeReject">取消</button>
      <button
        class="btn danger"
        type="button"
        :disabled="!reason.trim() || submitting || (rejecting.checkStatus !== '通过' && !manualConfirmed)"
        @click="doReject"
      >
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
  downloadApplicationFile,
  importApplication,
  listApplications,
  rejectApplication,
  type ApplicationStatus,
  type BookApplication,
  type CheckStatus
} from '../api/admin'
import { ApiError, ERR } from '../api/client'
import { fmtAgo, fmtTime, toneOf } from '../lib/format'
import { PLATFORMS, SKILL_PACK, promptOf } from '../lib/md-skill'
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
const approving = ref<BookApplication | null>(null)
const rejecting = ref<BookApplication | null>(null)
const reason = ref('')
const manualConfirmed = ref(false)
const importNow = ref(false)
const submitting = ref(false)
const importing = ref(false)
const ownFileInput = ref<HTMLInputElement | null>(null)

async function load() {
  loading.value = true
  error.value = ''
  traceId.value = ''
  try {
    // includePending：把「待检」也取回来，否则检测适配器未接入时队列永远是空的（FR-834）
    rows.value = await listApplications(status.value, true)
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

function openApprove(a: BookApplication) {
  approving.value = a
  manualConfirmed.value = false
  // 审核是业务结论、导入是技术过程，默认不合并：需要时由管理员显式勾选（BR-A7）
  importNow.value = false
}

function closeApprove() {
  approving.value = null
  manualConfirmed.value = false
}

async function doApprove() {
  const target = approving.value
  if (!target) return
  submitting.value = true
  busyId.value = target.applicationId
  blocked.value = ''
  try {
    const res = await approveApplication(target.applicationId, {
      importNow: importNow.value,
      manualConfirm: manualConfirmed.value
    })
    if (res.importTaskId) {
      toastOk(`已通过并建书，导入任务 ${res.importTaskId.slice(0, 8)}（${res.importStatus}）`)
    } else if (res.importError) {
      toastErr(`审核已通过、已建书，但导入未受理：${res.importError}。可到书目页重试`)
    } else {
      toastOk(`已通过，已建书目 ${res.bookId.slice(0, 8)}（${res.bookStatus}）`)
    }
    closeApprove()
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
    submitting.value = false
    busyId.value = ''
  }
}

function openReject(a: BookApplication) {
  rejecting.value = a
  reason.value = ''
  manualConfirmed.value = false
}

function closeReject() {
  rejecting.value = null
  reason.value = ''
  manualConfirmed.value = false
}

async function doReject() {
  const target = rejecting.value
  if (!target) return
  submitting.value = true
  try {
    await rejectApplication(target.applicationId, reason.value.trim(), manualConfirmed.value)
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

async function downloadFile(a: BookApplication) {
  try {
    await downloadApplicationFile(a.applicationId, a.fileName)
  } catch (e) {
    toastErr((e as ApiError).message)
  }
}

/** 补做导入：不传文件 = 用申请原文；传文件 = 用自己的文件（FR-836／FR-841） */
async function importWithFile(a: BookApplication, file?: File) {
  importing.value = true
  try {
    const res = await importApplication(a.applicationId, file)
    const same = res.sameAsApplication === true ? '；该文件与申请原文一致' : ''
    toastOk(res.idempotent ? `已存在相同任务：${res.taskId.slice(0, 8)}` : `导入已受理：${res.taskId.slice(0, 8)}（${res.status}）${same}`)
    await load()
  } catch (e) {
    toastErr((e as ApiError).message)
  } finally {
    importing.value = false
  }
}

function pickOwnFile() {
  ownFileInput.value?.click()
}

function onOwnFile(e: Event) {
  const target = e.target as HTMLInputElement
  const file = target.files?.[0]
  target.value = ''
  if (file && detail.value) void importWithFile(detail.value, file)
}

/** 「待检」不能说成「待检通过/已检测」：界面一律按"未检测"表述（FR-834） */
function checkLabel(checkStatus: CheckStatus): string {
  return checkStatus === '待检' ? '内容未检测' : checkStatus
}

function sha8(sha: string | null): string {
  return sha ? sha.slice(0, 8) : '—'
}

/** 复制某平台的转换指令（FR-823）。剪贴板不可用时退回到选中提示，不静默失败。 */
async function copyPrompt(platform: (typeof PLATFORMS)[number]) {
  const text = promptOf(platform)
  try {
    await navigator.clipboard.writeText(text)
    toastOk(`已复制「${platform.name}」转换指令，粘贴到对话框再把原文附在末尾`)
  } catch {
    toastErr('浏览器不允许直接写剪贴板，请改用「下载采集技能包」')
  }
}

/** 技能包以 Blob 下载，不额外占一个静态文件位，内容与指令同源。 */
function downloadSkillPack() {
  const blob = new Blob([SKILL_PACK], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = 'herbmind-底本转换技能包.md'
  link.click()
  URL.revokeObjectURL(url)
}

function fmtSize(bytes: number | null): string {
  if (!bytes) return '—'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

onMounted(load)
</script>
