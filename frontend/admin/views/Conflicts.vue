<template>
  <section class="card">
    <div class="card-h">
      <h2>冲突处置</h2>
      <span class="sub">GET /admin/conflicts · 同一字段多来源取值不一致</span>
      <span class="spacer"></span>
      <button class="btn sm" type="button" :disabled="loading" @click="load">
        <span v-if="loading" class="spinner"></span> 刷新
      </button>
    </div>

    <div class="filters mb">
      <div class="field">
        <label for="cs">处理状态</label>
        <select id="cs" v-model="status" class="select" @change="load">
          <option value="">全部</option>
          <option value="已检出">已检出</option>
          <option value="已确认差异">已确认差异</option>
          <option value="已修正">已修正</option>
          <option value="已驳回">已驳回</option>
        </select>
      </div>
      <div class="field">
        <label for="cod">是否超期</label>
        <select id="cod" v-model="overdue" class="select" @change="load">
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
      empty-text="没有符合条件的冲突"
      @retry="load"
    >
      <div class="tbl-wrap">
        <table class="tbl">
          <thead>
            <tr>
              <th>实体</th>
              <th>字段</th>
              <th style="min-width: 300px">取值 / 来源（并列，后端不判谁对）</th>
              <th>状态</th>
              <th>检出</th>
              <th style="width: 1%" class="nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="c in rows" :key="c.conflictId">
              <td>
                <div class="cell-main">{{ c.entityName }}</div>
                <div class="cell-sub">{{ c.entityType }} · <span class="mono">{{ shortId(c.entityId) }}</span></div>
              </td>
              <td><span class="badge line">{{ c.field }}</span></td>
              <td>
                <div class="grid c2" style="gap: 8px">
                  <div
                    v-for="(v, i) in c.values"
                    :key="i"
                    style="border: 1px solid var(--line); border-radius: 7px; padding: 7px 9px; background: var(--panel-2)"
                  >
                    <div style="font-weight: 500">{{ v }}</div>
                    <div class="cell-sub">{{ c.sources?.[i] || '来源未标注' }}</div>
                  </div>
                </div>
              </td>
              <td>
                <span class="badge" :class="toneOf(c.status)">{{ c.status }}</span>
                <div v-if="c.overdue" class="cell-sub"><span class="badge err">超期</span></div>
              </td>
              <td class="nowrap muted">{{ fmtAgo(c.createdAt) }}</td>
              <td class="nowrap">
                <button
                  class="btn sm primary"
                  type="button"
                  :disabled="c.status !== '已检出'"
                  @click="openHandle(c)"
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
        <code>values</code> 与 <code>sources</code> 一一对应且等长，后端<b>没有「胜出值」字段</b>
        —— 谁对由管理员判断，判断结果写进处理说明。只有「已检出」状态可以处理。
      </div>
    </div>
  </section>

  <Modal v-if="handling" title="处理冲突" width="600px" @close="closeHandle">
    <dl class="kv">
      <dt>实体</dt>
      <dd>{{ handling.entityName }}（{{ handling.entityType }}）</dd>
      <dt>字段</dt>
      <dd>{{ handling.field }}</dd>
      <dt>并列取值</dt>
      <dd>
        <div v-for="(v, i) in handling.values" :key="i" class="small">
          <b>{{ v }}</b> —— {{ handling.sources?.[i] || '来源未标注' }}
        </div>
      </dd>
    </dl>
    <div class="field">
      <label for="chs">处置结论</label>
      <select id="chs" v-model="nextStatus" class="select">
        <option value="已确认差异">已确认差异 —— 两说并存，不改数据</option>
        <option value="已修正">已修正 —— 已按某一说改正</option>
        <option value="已驳回">已驳回 —— 不构成冲突</option>
      </select>
    </div>
    <div class="field">
      <label for="chr">说明 <span style="color: var(--err)">*</span></label>
      <textarea
        id="chr"
        v-model="result"
        class="textarea"
        rows="3"
        maxlength="300"
        placeholder="如：以《伤寒论》宋本为准，已改「三两」为「二两」"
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
import { handleConflict, listConflicts, type Conflict, type ConflictStatus } from '../api/admin'
import { ApiError, ERR } from '../api/client'
import { fmtAgo, toneOf } from '../lib/format'
import { toastErr, toastOk } from '../lib/toast'

const status = ref<ConflictStatus | ''>('已检出')
const overdue = ref<boolean | ''>('')
const rows = ref<Conflict[]>([])
const loading = ref(false)
const error = ref('')
const traceId = ref('')

const handling = ref<Conflict | null>(null)
const nextStatus = ref<'已确认差异' | '已修正' | '已驳回'>('已修正')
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
    rows.value = await listConflicts({ status: status.value, overdue: overdue.value })
  } catch (e) {
    const err = e as ApiError
    error.value = err.message
    traceId.value = err.traceId || ''
    rows.value = []
  } finally {
    loading.value = false
  }
}

function openHandle(c: Conflict) {
  handling.value = c
  nextStatus.value = '已修正'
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
    await handleConflict(target.conflictId, nextStatus.value, result.value.trim())
    toastOk('已提交处置结论')
    closeHandle()
    await load()
  } catch (e) {
    const err = e as ApiError
    handleError.value =
      err.code === ERR.BAD_STATE ? `该冲突已处理或状态已变化：${err.message}` : err.message
    if (err.code === ERR.BAD_STATE) toastErr('状态已变化，请刷新')
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>
