<template>
  <div class="page-head">
    <span class="ph-bar"></span>
    <h1 class="serif">申请书目</h1>
    <div class="ph-extra">
      <RouterLink class="btn ghost sm" to="/library">进入典籍浏览 →</RouterLink>
    </div>
  </div>

  <p class="muted" style="margin-top:10px">
    申请入藏一本书：填写书目信息并上传书籍原文，提交后由管理员审核（含内容核验），通过即进入导入队列。
  </p>

  <!-- 提交申请 -->
  <section class="card" style="margin-top:18px">
    <h3>提交申请</h3>
    <form class="appform" @submit.prevent="onSubmit">
      <div class="field">
        <label>书名 <i class="req">*</i></label>
        <input v-model.trim="form.title" class="input" maxlength="200" placeholder="如：伤寒论讲义" />
      </div>
      <div class="field">
        <label>作者 <i class="req">*</i></label>
        <input v-model.trim="form.author" class="input" maxlength="100" placeholder="如：张仲景" />
      </div>
      <div class="field">
        <label>朝代</label>
        <input v-model.trim="form.dynasty" class="input" maxlength="50" placeholder="如：汉（可空）" />
      </div>
      <div class="field">
        <label>版本 <i class="req">*</i></label>
        <input v-model.trim="form.edition" class="input" maxlength="200" placeholder="如：明赵开美本" />
      </div>
      <div class="field span2">
        <label>目录 <i class="req">*</i></label>
        <textarea v-model.trim="form.catalog" class="input" rows="3" placeholder="按章节列出目录，用于审核与建章" />
      </div>
      <div class="field span2">
        <label>用途说明 <i class="req">*</i></label>
        <textarea v-model.trim="form.purpose" class="input" rows="2" placeholder="这本书准备用于哪些学习场景" />
      </div>

      <div class="field span2">
        <label>书籍原文 <i class="req">*</i></label>
        <p class="muted small">
          请上传书籍原文：仅支持 .docx（Word 2007 及以上），单个文件不超过 20MB
        </p>
        <input ref="fileInput" type="file" accept=".docx" style="display:none" @change="onPick" />
        <div v-if="!file" class="filebox empty">
          <button type="button" class="btn ghost sm" @click="fileInput?.click()">选择文件</button>
          <span class="muted small">尚未选择文件</span>
        </div>
        <div v-else class="filebox">
          <b>{{ file.name }}</b>
          <span class="muted small">{{ sizeText(file.size) }}</span>
          <button type="button" class="btn ghost sm" @click="clearFile">移除</button>
        </div>
        <p v-if="fileError" class="err">{{ fileError }}</p>
      </div>

      <p v-if="formError" class="err span2">{{ formError }}</p>

      <div class="span2" style="display:flex;gap:12px;align-items:center">
        <button class="btn primary" :disabled="!canSubmit">
          {{ submitting ? '正在上传…' : '提交申请' }}
        </button>
        <span v-if="!file && !submitting" class="muted small">请上传书籍原文</span>
      </div>
    </form>
  </section>

  <!-- 我的申请 -->
  <section class="card" style="margin-top:18px">
    <div style="display:flex;justify-content:space-between;align-items:center;gap:10px">
      <h3>我的申请</h3>
      <button class="btn ghost sm" @click="load">刷新</button>
    </div>

    <p v-if="loading" class="muted" style="margin-top:12px">加载中…</p>
    <p v-else-if="loadError" class="err" style="margin-top:12px">
      {{ loadError }}
      <button class="btn ghost sm" style="margin-left:10px" @click="load">重试</button>
    </p>
    <p v-else-if="!list.length" class="muted" style="margin-top:12px">
      还没有提交过申请。填好上面的表单并上传书籍原文即可。
    </p>

    <div v-else class="applist">
      <article v-for="a in list" :key="a.applicationId" class="rowitem">
        <div class="rowmain">
          <div class="rowtitle">
            <b>{{ a.title }}</b>
            <span class="chip" :class="statusClass(a.status)">{{ a.status }}</span>
            <span v-if="a.checkStatus === '待检'" class="chip gold">内容未检测（需人工核验）</span>
          </div>
          <div class="muted small" style="margin-top:6px">
            {{ a.author }}<template v-if="a.dynasty"> · {{ a.dynasty }}</template> · {{ a.edition }}
          </div>
          <div class="muted small" style="margin-top:4px">
            提交时间：{{ timeText(a.submittedAt) }}
            <template v-if="a.reviewedAt">　审核时间：{{ timeText(a.reviewedAt) }}</template>
          </div>
          <div class="muted small" style="margin-top:4px">
            书籍原文：<template v-if="a.fileName">{{ a.fileName }}（{{ sizeText(a.fileSize) }}）</template>
            <template v-else>未携带（历史申请）</template>
          </div>
          <div v-if="a.status === '驳回' && a.rejectReason" class="reject">
            驳回理由：{{ a.rejectReason }}
          </div>
        </div>
        <div class="rowside">
          <button v-if="a.fileName" class="btn ghost sm" @click="download(a)">下载原文</button>
          <span v-else class="muted small">无原文</span>
        </div>
      </article>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  downloadMyApplicationFile,
  myBookApplications,
  submitBookApplication,
  type BookApplication,
  type BookApplicationReq
} from '@/api/v3'
import { toast } from '@/utils/toast'

const MAX_BYTES = 20 * 1024 * 1024

const form = reactive<BookApplicationReq>({
  title: '',
  author: '',
  dynasty: '',
  edition: '',
  catalog: '',
  purpose: ''
})
const file = ref<File | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)
const fileError = ref('')
const formError = ref('')
const submitting = ref(false)

const list = ref<BookApplication[]>([])
const loading = ref(false)
const loadError = ref('')

const canSubmit = computed(() => {
  if (submitting.value || !file.value) return false
  return Boolean(
    form.title && form.author && form.edition && form.catalog && form.purpose
  )
})

function onPick(e: Event) {
  const picked = (e.target as HTMLInputElement).files?.[0]
  ;(e.target as HTMLInputElement).value = ''
  if (!picked) return
  fileError.value = ''
  if (!picked.name.toLowerCase().endsWith('.docx')) {
    file.value = null
    fileError.value = '仅支持 .docx（Word 2007 及以上），请重新选择'
    return
  }
  if (picked.size > MAX_BYTES) {
    file.value = null
    fileError.value = `文件 ${sizeText(picked.size)}，超过 20MB 上限`
    return
  }
  file.value = picked
}

function clearFile() {
  file.value = null
  fileError.value = ''
}

async function onSubmit() {
  if (!canSubmit.value) return
  formError.value = ''
  submitting.value = true
  try {
    await submitBookApplication({ ...form }, file.value as File)
    toast('已提交，等待管理员审核（含内容核验）')
    resetForm()
    await load()
  } catch (e) {
    formError.value = (e as Error).message || '提交失败，请稍后重试'
  } finally {
    submitting.value = false
  }
}

function resetForm() {
  form.title = ''
  form.author = ''
  form.dynasty = ''
  form.edition = ''
  form.catalog = ''
  form.purpose = ''
  file.value = null
  fileError.value = ''
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    list.value = await myBookApplications()
  } catch (e) {
    loadError.value = (e as Error).message || '申请列表加载失败'
  } finally {
    loading.value = false
  }
}

async function download(a: BookApplication) {
  try {
    const blob = await downloadMyApplicationFile(a.applicationId)
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = a.fileName || '书籍原文.docx'
    link.click()
    URL.revokeObjectURL(url)
  } catch (e) {
    toast((e as Error).message || '下载失败')
  }
}

function statusClass(status: string) {
  if (status === '通过') return 'primary'
  if (status === '驳回') return 'accent'
  return ''
}

function sizeText(size?: number | null) {
  if (!size || size < 0) return '—'
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

function timeText(value?: string | null) {
  if (!value) return '—'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return value
  return d.toLocaleString('zh-CN', { hour12: false })
}

onMounted(load)
</script>

<style scoped>
.appform {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px 18px;
  margin-top: 14px;
}
.appform .span2 {
  grid-column: 1 / -1;
}
.req {
  color: var(--error);
  font-style: normal;
}
.err {
  color: var(--error);
  font-size: 13px;
  margin-top: 6px;
}
.filebox {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 8px;
  padding: 10px 12px;
  border: 1px dashed var(--border-strong);
  border-radius: var(--radius);
}
.filebox.empty {
  border-style: dashed;
}
.applist {
  margin-top: 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rowitem {
  display: flex;
  gap: 14px;
  align-items: flex-start;
  justify-content: space-between;
  padding: 14px 16px;
  border: 1px solid var(--border);
  border-radius: var(--radius);
  background: var(--surface);
}
.rowmain {
  min-width: 0;
}
.rowtitle {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.rowside {
  flex: none;
}
.reject {
  margin-top: 8px;
  font-size: 13px;
  color: #b4552f;
}
@media (max-width: 900px) {
  .appform {
    grid-template-columns: 1fr;
  }
}
</style>
