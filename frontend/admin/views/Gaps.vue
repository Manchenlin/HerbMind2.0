<template>
  <section class="card">
    <div class="card-h">
      <h2>内容缺口</h2>
      <span class="sub">GET /admin/gaps · 学习端提问拒答时自动入队</span>
      <span class="spacer"></span>
      <button class="btn sm" type="button" :disabled="loading" @click="load">
        <span v-if="loading" class="spinner"></span> 刷新
      </button>
    </div>

    <div class="filters mb">
      <div class="field">
        <label for="gs">处理状态</label>
        <select id="gs" v-model="status" class="select" @change="load">
          <option value="">全部</option>
          <option value="待处理">待处理</option>
          <option value="已补">已补</option>
          <option value="不可补">不可补</option>
        </select>
      </div>
      <div class="field">
        <label for="od">是否超期</label>
        <select id="od" v-model="overdue" class="select" @change="load">
          <option value="">不限</option>
          <option :value="true">只看超期</option>
          <option :value="false">只看未超期</option>
        </select>
      </div>
      <span class="spacer" style="flex: 1"></span>
      <span class="small muted">共 {{ rows.length }} 条</span>
    </div>

    <StateBlock
      :loading="loading"
      :error="error"
      :trace-id="traceId"
      :empty="!rows.length"
      empty-text="没有符合条件的缺口"
      @retry="load"
    >
      <div class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th>问题原文</th>
              <th>关联书目</th>
              <th>检测</th>
              <th>状态</th>
              <th>入队</th>
              <th>处理</th>
              <th style="width: 1%" class="nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="g in rows" :key="g.gapId">
              <td style="max-width: 420px">
                <div class="cell-main">{{ g.questionText }}</div>
                <div class="cell-sub mono">{{ g.gapId }}</div>
              </td>
              <td>
                <div>{{ g.bookTitle || '—' }}</div>
                <div v-if="g.bookId" class="cell-sub mono">{{ shortId(g.bookId) }}</div>
              </td>
              <td><span class="badge" :class="toneOf(g.checkStatus)">{{ g.checkStatus }}</span></td>
              <td>
                <span class="badge" :class="toneOf(g.status)">{{ g.status }}</span>
                <span v-if="g.overdue" class="badge err" style="margin-left: 6px">超期</span>
              </td>
              <td class="nowrap muted">{{ fmtAgo(g.queuedAt) }}</td>
              <td style="max-width: 220px">
                <template v-if="g.handledAt || g.handler">
                  <div class="small">{{ g.handler || '—' }} · {{ fmtAgo(g.handledAt) }}</div>
                  <div class="cell-sub">{{ g.handleResult || '—' }}</div>
                </template>
                <span v-else class="muted">未处理</span>
              </td>
              <td class="nowrap">
                <button
                  class="btn sm primary"
                  type="button"
                  :disabled="g.status !== '待处理'"
                  @click="openHandle(g)"
                >
                  处理
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </StateBlock>

    <div class="note mt">
      <span class="i">i</span>
      <div>
        缺口来自学习端「提问」被拒答时会话：问题 → 缺口 → 治理，形成闭环。
        处理时只能是 <code>已补</code> 或 <code>不可补</code>，且必须写处理结果（<code>result</code> 必填）。
        <b>注意：标「已补」不会改动任何内容</b>——补内容要先改底本再重导，系统只记录结论、不做校验。
      </div>
    </div>
  </section>

  <Modal v-if="handling" title="处理缺口" width="560px" @close="closeHandle">
    <dl class="kv">
      <dt>缺口</dt>
      <dd class="mono">{{ handling.gapId }}</dd>
      <dt>问题</dt>
      <dd>{{ handling.questionText }}</dd>
      <dt>书目</dt>
      <dd>{{ handling.bookTitle || '—' }}</dd>
    </dl>
    <div class="field">
      <label for="hs">处理结果类型</label>
      <select id="hs" v-model="nextStatus" class="select">
        <option value="已补">已补 —— 内容已补进底本</option>
        <option value="不可补">不可补 —— 说明为什么不补</option>
      </select>
    </div>

    <div v-if="nextStatus === '已补'" class="note">
      <span class="i">i</span>
      <div>
        <p style="margin: 0 0 6px">
          系统<b>不替你把内容补进去</b>，它只记录"这条已经补上了"这个结论。真正补的动作在系统外，顺序是：
        </p>
        <p style="margin: 0 0 4px">① 把缺的内容补进这本书的底本文件（md／docx）；</p>
        <p style="margin: 0 0 4px">② 重新导入并入队（章节与正文会按新底本重建）；</p>
        <p style="margin: 0 0 6px">③ 回来标「已补」，并在下面写清<b>补在哪一章、哪一段</b>，方便事后核对。</p>
        <p style="margin: 0">
          系统不会自动校验到底补上没有——这一步靠人工把关。没补却标了「已补」，
          这条缺口就再也不会出现在待处理里。
        </p>
      </div>
    </div>

    <div v-else class="note">
      <span class="i">i</span>
      <div>
        不可补＝这本书里本来就没有、或不该有这条内容（例如超出底本范围、属现代药理研究）。
        请写清判断依据，之后同名问题再被拒答时会重新入队，但这条不会。
      </div>
    </div>

    <div class="field">
      <label for="hr">处理结果说明 <span style="color: var(--err)">*</span></label>
      <textarea
        id="hr"
        v-model="result"
        class="textarea"
        rows="3"
        maxlength="300"
        :placeholder="
          nextStatus === '已补'
            ? '如：已补入「第四节 湿温病证治」第 3 段并重导'
            : '如：非本课程范围，属现代药理内容'
        "
      ></textarea>
      <div class="hint">{{ result.length }} / 300</div>
    </div>
    <div v-if="handleError" class="note err">
      <span class="i">!</span>
      <div>{{ handleError }}</div>
    </div>
    <template #footer>
      <button class="btn" type="button" @click="closeHandle">取消</button>
      <button class="btn primary" type="button" :disabled="saving || !result.trim()" @click="doHandle">
        {{ saving ? '提交中…' : '提交' }}
      </button>
    </template>
  </Modal>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import Modal from '../components/Modal.vue'
import StateBlock from '../components/StateBlock.vue'
import { handleGap, listGaps, type Gap, type GapStatus } from '../api/admin'
import { ApiError, ERR } from '../api/client'
import { fmtAgo, toneOf } from '../lib/format'
import { toastErr, toastOk } from '../lib/toast'

const status = ref<GapStatus | ''>('待处理')
const overdue = ref<boolean | ''>('')
const rows = ref<Gap[]>([])
const loading = ref(false)
const error = ref('')
const traceId = ref('')

const handling = ref<Gap | null>(null)
const nextStatus = ref<'已补' | '不可补'>('已补')
const result = ref('')
const saving = ref(false)
const handleError = ref('')

function shortId(id: string): string {
  return id.length > 12 ? `${id.slice(0, 8)}…` : id
}

async function load() {
  loading.value = true
  error.value = ''
  traceId.value = ''
  try {
    rows.value = await listGaps({ status: status.value, overdue: overdue.value })
  } catch (e) {
    const err = e as ApiError
    error.value = err.message
    traceId.value = err.traceId || ''
    rows.value = []
  } finally {
    loading.value = false
  }
}

function openHandle(g: Gap) {
  handling.value = g
  nextStatus.value = '已补'
  result.value = ''
  handleError.value = ''
}

function closeHandle() {
  handling.value = null
}

async function doHandle() {
  const target = handling.value
  if (!target) return
  saving.value = true
  handleError.value = ''
  try {
    await handleGap(target.gapId, nextStatus.value, result.value.trim())
    toastOk('已提交处理结果')
    closeHandle()
    await load()
  } catch (e) {
    const err = e as ApiError
    handleError.value =
      err.code === ERR.BAD_STATE ? `该缺口已被处理或状态已变化：${err.message}` : err.message
    if (err.code === ERR.BAD_STATE) toastErr('状态已变化，请刷新')
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>
