<template>
  <section class="card">
    <div class="card-h">
      <h2>词表运营</h2>
      <span class="sub">当前修订号 #{{ vocabRevision }}</span>
      <span class="spacer"></span>
      <button class="btn sm" type="button" :disabled="busy" @click="reloadCurrent">
        <span v-if="busy" class="spinner"></span> 刷新
      </button>
    </div>

    <div class="tabs">
      <button
        v-for="t in TABS"
        :key="t.key"
        type="button"
        :class="{ on: tab === t.key }"
        @click="switchTab(t.key)"
      >
        {{ t.label }}
        <span v-if="t.key === 'todo' && todoTotal" class="badge line" style="margin-left: 6px">
          {{ todoTotal }}
        </span>
      </button>
    </div>

    <!-- ① 待办：全库里还没进词表的名字、全库挂着的碰撞 -->
    <template v-if="tab === 'todo'">
      <div class="filters mb">
        <div class="field" style="width: 200px">
          <label for="pt">类型</label>
          <select id="pt" v-model="pendingType" class="select" @change="loadPending(1)">
            <option value="">全部</option>
            <option value="herb">药味未匹配（{{ pending.counts.herb }}）</option>
            <option value="formula">方名未确认（{{ pending.counts.formula }}）</option>
            <option value="collision">碰撞挂起（{{ pending.counts.collision }}）</option>
          </select>
        </div>
        <span class="spacer" style="flex: 1"></span>
        <span class="small muted">共 {{ pending.total }} 条</span>
      </div>

      <StateBlock
        :loading="pendingLoading"
        :error="pendingError"
        :trace-id="pendingTraceId"
        :empty="!pending.list.length"
        empty-text="没有待处理项：库里的药名、方名都在词表里，也没有挂着的碰撞"
        @retry="loadPending(pending.page)"
      >
        <div class="tbl-wrap">
          <table class="tbl">
            <thead>
              <tr>
                <th>类型</th>
                <th>名字</th>
                <th>出处 / 原文</th>
                <th>涉及</th>
                <th style="width: 1%" class="nowrap">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="p in pending.list" :key="p.type + ':' + p.targetId">
                <td class="nowrap">
                  <span class="badge" :class="p.type === 'collision' ? 'warn' : 'info'">
                    {{ p.label }}
                  </span>
                </td>
                <td style="max-width: 220px">
                  <div class="cell-main">{{ p.name || p.ref }}</div>
                </td>
                <td style="max-width: 320px">
                  <div class="cell-sub">{{ whereOf(p) }}</div>
                  <div class="small">{{ p.excerpt || '—' }}</div>
                </td>
                <td class="small" style="max-width: 160px">
                  <div>{{ scopeOf(p) }}</div>
                </td>
                <td class="nowrap">
                  <div class="btn-group">
                    <template v-if="p.type === 'collision'">
                      <button class="btn sm" type="button" @click="gotoTask(p.taskId)">
                        去任务里处置
                      </button>
                    </template>
                    <template v-else>
                      <button
                        class="btn sm primary"
                        type="button"
                        @click="openConfirm(p.name || '', kindOf(p.type))"
                      >
                        确认为{{ p.type === 'herb' ? '药味' : '方剂' }}
                      </button>
                      <button
                        class="btn sm danger"
                        type="button"
                        @click="openReject(p.name || '', kindOf(p.type))"
                      >
                        标为噪声
                      </button>
                    </template>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </StateBlock>

      <Pager
        v-model:page="pending.page"
        v-model:size="pending.size"
        :total="pending.total"
        :loading="pendingLoading"
        @update:page="loadPending"
      />

      <div class="note mt">
        <span class="i">i</span>
        <div>
          <p style="margin: 0 0 6px">
            <b>这些条目不是队列，是每次打开现查出来的</b>：词表一改，下次刷新就少一条，不必重导。
          </p>
          <p style="margin: 0 0 4px">
            <b>药味未匹配</b>：导入时把组成行拆成「药名＋剂量」，这个词在词表里既没有、也没被标为噪声，
            于是建了药味行却没进词表——组成照常入库，只是不参与判分。
          </p>
          <p style="margin: 0 0 4px">
            <b>方名未确认</b>：正文里认出的方名，归一值在词表里查无此项（或登记为「否」），
            因此没计入匹配率、也不进题池。
          </p>
          <p style="margin: 0 0 4px">
            <b>碰撞挂起</b>：同一次导入里两段正文归一值相同、显示值不同（繁简／异体／同形），确认前两条都不入库。
            碰撞不在这里处置——补写入库要靠导入时存下的整段正文，得回对应任务里做。
          </p>
          <p style="margin: 0">
            <b>确认</b>后立即生效（判分与匹配率都按新词表算）；<b>登记别名</b>只对之后的导入生效，
            不会回改已入库的行，所以入口放在「词表本体」——对已入表的规范名加异写才对得上。
          </p>
        </div>
      </div>
    </template>

    <!-- ② 词表本体 -->
    <template v-else-if="tab === 'items'">
      <form class="filters mb" @submit.prevent="loadItems(1)">
        <div class="field" style="width: 150px">
          <label for="ik">类别</label>
          <select id="ik" v-model="itemKind" class="select" @change="loadItems(1)">
            <option value="">全部</option>
            <option value="herb">药味</option>
            <option value="formula">方剂</option>
            <option value="停用">停用名单</option>
          </select>
        </div>
        <div class="field" style="width: 150px">
          <label for="is">状态</label>
          <select id="is" v-model="itemStatus" class="select" @change="loadItems(1)">
            <option value="">全部</option>
            <option value="active">在用</option>
            <option value="stopped">已停用</option>
          </select>
        </div>
        <div class="field" style="width: 220px">
          <label for="iq">搜名字</label>
          <input id="iq" v-model.trim="itemQ" class="input" placeholder="原字或简体都行" />
        </div>
        <button class="btn primary" type="submit" :disabled="itemsLoading">搜索</button>
        <span class="spacer" style="flex: 1"></span>
        <button class="btn" type="button" @click="openConfirm('', 'herb')">＋ 确认新条目</button>
      </form>

      <StateBlock
        :loading="itemsLoading"
        :error="itemsError"
        :trace-id="itemsTraceId"
        :empty="!items.list.length"
        empty-text="没有符合条件的词表条目"
        @retry="loadItems(items.page)"
      >
        <div class="tbl-wrap">
          <table class="tbl">
            <thead>
              <tr>
                <th>名字</th>
                <th>类别</th>
                <th>归一值</th>
                <th>指向</th>
                <th>状态</th>
                <th>来源</th>
                <th>修订号</th>
                <th style="width: 1%" class="nowrap">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="it in items.list" :key="it.itemId">
                <td>
                  <div class="cell-main">{{ it.display }}</div>
                  <div class="cell-sub mono">{{ shortId(it.itemId) }}</div>
                </td>
                <td>
                  <span class="badge" :class="it.kind === '药味' ? 'info' : it.kind === '方剂' ? 'brand' : 'warn'">
                    {{ it.kind }}
                  </span>
                </td>
                <td class="mono small">{{ it.normName }}</td>
                <td class="small">
                  <span v-if="it.canonicalId">{{ it.canonicalDisplay || shortId(it.canonicalId) }}</span>
                  <span v-else class="muted">规范名</span>
                </td>
                <td>
                  <span class="badge" :class="it.status === 'active' ? 'ok' : 'err'">
                    {{ it.status === 'active' ? '在用' : '已停用' }}
                  </span>
                </td>
                <td class="small muted">{{ it.source }}</td>
                <td class="mono small">#{{ it.revision }}</td>
                <td class="nowrap">
                  <div class="btn-group">
                    <button
                      class="btn sm ghost"
                      type="button"
                      :disabled="it.status !== 'active' || !!it.canonicalId"
                      :title="
                        it.canonicalId
                          ? '别名不能再当别人的规范名'
                          : it.status !== 'active'
                            ? '已停用的名字不能再挂别名'
                            : ''
                      "
                      @click="openAliasFor(it)"
                    >
                      加别名
                    </button>
                    <button
                      class="btn sm danger"
                      type="button"
                      :disabled="it.status !== 'active'"
                      @click="openReject(it.display, it.kind === '方剂' ? 'formula' : 'herb')"
                    >
                      标为噪声
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </StateBlock>

      <Pager
        v-model:page="items.page"
        v-model:size="items.size"
        :total="items.total"
        :loading="itemsLoading"
        @update:page="loadItems"
      />

      <div class="note mt">
        <span class="i">i</span>
        <div>
          <p style="margin: 0 0 6px">
            确认与别名<b>立即生效</b>：词表一改，导入判定与判分读的就是新词表，不必重启。
          </p>
          <p style="margin: 0">
            已被标为噪声的名字不会被种子文件复活，也不会再进待处理清单；
            <b>解除停用</b>目前没有接口，已停用的行只能看、不能改（要恢复得先补端点）。
          </p>
        </div>
      </div>
    </template>

    <!-- ③ 变更流水 -->
    <template v-else>
      <div class="filters mb">
        <div class="field" style="width: 190px">
          <label for="ra">动作</label>
          <select id="ra" v-model="revAction" class="select" @change="loadRevisions(1)">
            <option value="">全部</option>
            <option v-for="a in ACTIONS" :key="a" :value="a">{{ a }}</option>
          </select>
        </div>
        <span class="spacer" style="flex: 1"></span>
        <span class="small muted">共 {{ revisions.total }} 次变更</span>
      </div>

      <StateBlock
        :loading="revLoading"
        :error="revError"
        :trace-id="revTraceId"
        :empty="!revisions.list.length"
        empty-text="还没有词表变更"
        @retry="loadRevisions(revisions.page)"
      >
        <div class="tbl-wrap">
          <table class="tbl">
            <thead>
              <tr>
                <th>修订号</th>
                <th>时间</th>
                <th>谁改的</th>
                <th>动作</th>
                <th>对象</th>
                <th style="width: 1%"></th>
              </tr>
            </thead>
            <tbody>
              <template v-for="r in revisions.list" :key="r.revision">
                <tr>
                  <td class="mono nowrap">#{{ r.revision }}</td>
                  <td class="nowrap">
                    <div>{{ fmtTime(r.createdAt) }}</div>
                    <div class="cell-sub">{{ fmtAgo(r.createdAt) }}</div>
                  </td>
                  <td class="nowrap">
                    <div>{{ r.actorAccount || (r.actorId ? shortId(r.actorId) : '系统') }}</div>
                  </td>
                  <td><span class="badge brand">{{ r.action }}</span></td>
                  <td class="mono small">{{ r.target || '—' }}</td>
                  <td>
                    <button
                      v-if="r.detail"
                      class="btn xs"
                      type="button"
                      @click="expanded = expanded === r.revision ? 0 : r.revision"
                    >
                      {{ expanded === r.revision ? '收起' : '明细' }}
                    </button>
                    <span v-else class="muted small">—</span>
                  </td>
                </tr>
                <tr v-if="expanded === r.revision && r.detail">
                  <td colspan="6" style="background: var(--panel-2)">
                    <pre
                      class="mono"
                      style="margin: 0; white-space: pre-wrap; word-break: break-word; font-size: 12px; line-height: 1.6"
                    >{{ prettyJson(r.detail) }}</pre>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>
      </StateBlock>

      <Pager
        v-model:page="revisions.page"
        v-model:size="revisions.size"
        :total="revisions.total"
        :loading="revLoading"
        @update:page="loadRevisions"
      />

      <div class="note mt">
        <span class="i">i</span>
        <div>
          流水<b>只增不改</b>：修订号就是主键，越改越大。想让词表回到某次之前的状态，
          不是删旧记录，而是再改一次（会得到新的修订号）。
        </div>
      </div>
    </template>

    <!-- 三个动作共用一张表单：确认新条目 / 登记别名 / 标为噪声 -->
    <Modal v-if="form.open" :title="FORM_TITLES[form.kind]" width="580px" @close="closeForm">
      <div class="field">
        <label for="ft">类别 <span style="color: var(--err)">*</span></label>
        <select id="ft" v-model="form.type" class="select" :disabled="form.kind === 'alias' && !!form.canonical">
          <option value="herb">药味</option>
          <option value="formula">方剂</option>
        </select>
      </div>

      <template v-if="form.kind === 'confirm'">
        <div class="field">
          <label for="fn">名字 <span style="color: var(--err)">*</span></label>
          <input id="fn" v-model.trim="form.name" class="input" placeholder="原文里的写法" />
        </div>
        <div class="field">
          <label for="fnn">归一值</label>
          <input id="fnn" v-model.trim="form.normName" class="input" placeholder="留空＝按名字自动归一" />
        </div>
        <div class="field">
          <label for="fa">同时登记的别名</label>
          <input id="fa" v-model.trim="form.aliases" class="input" placeholder="多个用逗号分隔，可空" />
        </div>
        <div class="note">
          <span class="i">i</span>
          <div>
            同一个归一值只能有一条规范名：这个词已经在词表里会返回 <code>3004</code>；
            已被判为噪声的名字要先解除停用才能再确认。
          </div>
        </div>
      </template>

      <template v-else-if="form.kind === 'alias'">
        <div class="field">
          <label for="fa2">别名 <span style="color: var(--err)">*</span></label>
          <input id="fa2" v-model.trim="form.alias" class="input" placeholder="原文里的异写" />
        </div>
        <div class="field">
          <label for="fc">指向的规范名 <span style="color: var(--err)">*</span></label>
          <input id="fc" v-model.trim="form.canonical" class="input" placeholder="必须是已在用、且不是别名的名字" />
        </div>
        <div class="note">
          <span class="i">i</span>
          <div>
            别名只是"指向"，不新增实体：导入时遇到别名按规范名归并，组成与判分都算同一条。
            指向自己返 <code>1001</code>，指向另一个别名返 <code>3005</code>。
          </div>
        </div>
      </template>

      <template v-else>
        <div class="field">
          <label for="fr2">名字 <span style="color: var(--err)">*</span></label>
          <input id="fr2" v-model.trim="form.name" class="input" />
        </div>
        <div class="field">
          <label for="fr3">为什么判为噪声</label>
          <input id="fr3" v-model.trim="form.reason" class="input" placeholder="例如：叙述里的虚词，不是药名" />
        </div>
        <div class="note warn">
          <span class="i">!</span>
          <div>
            标为噪声＝写进停用名单：这个词不再进待处理清单、不再算未匹配。
            种子文件合并时会跳过已停用的名字，所以它不会被下一次启动复活。
          </div>
        </div>
      </template>

      <div v-if="form.error" class="note err">
        <span class="i">!</span>
        <div>{{ form.error }}</div>
      </div>

      <template #footer>
        <button class="btn primary" type="button" :disabled="form.submitting" @click="submitForm">
          {{ form.submitting ? '提交中…' : '提交' }}
        </button>
        <button class="btn" type="button" :disabled="form.submitting" @click="closeForm">取消</button>
      </template>
    </Modal>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import Pager from '../components/Pager.vue'
import StateBlock from '../components/StateBlock.vue'
import Modal from '../components/Modal.vue'
import {
  confirmVocabItem,
  listVocabItems,
  listVocabPending,
  listVocabRevisions,
  rejectVocabItem,
  registerVocabAlias,
  type VocabItem,
  type VocabKind,
  type VocabPendingItem,
  type VocabPendingType,
  type VocabRevisionRow
} from '../api/admin'
import { ApiError } from '../api/client'
import { fmtAgo, fmtTime, prettyJson } from '../lib/format'
import { toastOk, toastErr } from '../lib/toast'

type TabKey = 'todo' | 'items' | 'revisions'

const TABS: { key: TabKey; label: string }[] = [
  { key: 'todo', label: '待处理' },
  { key: 'items', label: '词表本体' },
  { key: 'revisions', label: '变更流水' }
]

const ACTIONS = ['确认新实体', '登记别名', '标为噪声', '种子合并']
const FORM_TITLES: Record<'confirm' | 'alias' | 'reject', string> = {
  confirm: '确认新条目',
  alias: '登记别名',
  reject: '标为噪声'
}

const tab = ref<TabKey>('todo')
const vocabRevision = ref(0)
const busy = computed(() => pendingLoading.value || itemsLoading.value || revLoading.value)

function shortId(id: string | null): string {
  if (!id) return '—'
  return id.length > 12 ? `${id.slice(0, 8)}…` : id
}

/* ---------- ① 待办 ---------- */

const pendingType = ref<VocabPendingType | ''>('')
const pendingLoading = ref(false)
const pendingError = ref('')
const pendingTraceId = ref('')
const pending = reactive({
  list: [] as VocabPendingItem[],
  total: 0,
  page: 1,
  size: 20,
  counts: { herb: 0, formula: 0, collision: 0 } as Record<VocabPendingType, number>
})
const todoTotal = computed(
  () => pending.counts.herb + pending.counts.formula + pending.counts.collision
)

/** 待处理里的类型直接对应词表类别（碰撞不经这里，不会传进来） */
function kindOf(type: VocabPendingType): VocabKind {
  return type === 'formula' ? 'formula' : 'herb'
}

/** 「涉及」列的合并口径：药味看被引用处数，方名与碰撞看书目。 */
function scopeOf(p: VocabPendingItem): string {
  if (p.type === 'herb') return `${p.occurrences} 处组成 · ${p.bookCount} 本书`
  if (p.type === 'formula') return `${p.bookCount} 本书`
  return '—'
}

/** 出处定位：书 · 章 · 第几条，照着就能翻回原文。 */
function whereOf(p: VocabPendingItem): string {
  const parts = [p.bookName, p.chapterName, p.clauseNo].filter(Boolean)
  return parts.length ? parts.join(' · ') : '出处待查'
}

async function loadPending(p = 1) {
  pendingLoading.value = true
  pendingError.value = ''
  pendingTraceId.value = ''
  try {
    const res = await listVocabPending({
      type: pendingType.value,
      page: p,
      size: pending.size
    })
    pending.list = res.list
    pending.total = res.total
    pending.page = res.page
    pending.size = res.size
    pending.counts = res.counts
  } catch (e) {
    const err = e as ApiError
    pendingError.value = err.message
    pendingTraceId.value = err.traceId || ''
    pending.list = []
    pending.total = 0
  } finally {
    pendingLoading.value = false
  }
}

function gotoTask(taskId: string | null) {
  if (!taskId) {
    toastErr('这条碰撞没有关联任务，去不了')
    return
  }
  location.hash = `/task/${taskId}?tab=review`
}

/* ---------- ② 词表本体 ---------- */

const itemKind = ref<'' | 'herb' | 'formula' | '停用'>('')
const itemStatus = ref<'' | 'active' | 'stopped'>('')
const itemQ = ref('')
const itemsLoading = ref(false)
const itemsError = ref('')
const itemsTraceId = ref('')
const items = reactive({ list: [] as VocabItem[], total: 0, page: 1, size: 20 })

async function loadItems(p = 1) {
  itemsLoading.value = true
  itemsError.value = ''
  itemsTraceId.value = ''
  try {
    const res = await listVocabItems({
      kind: itemKind.value,
      status: itemStatus.value,
      q: itemQ.value,
      page: p,
      size: items.size
    })
    items.list = res.list
    items.total = res.total
    items.page = res.page
    items.size = res.size
    vocabRevision.value = res.vocabRevision
  } catch (e) {
    const err = e as ApiError
    itemsError.value = err.message
    itemsTraceId.value = err.traceId || ''
    items.list = []
    items.total = 0
  } finally {
    itemsLoading.value = false
  }
}

/* ---------- ③ 变更流水 ---------- */

const revAction = ref('')
const revLoading = ref(false)
const revError = ref('')
const revTraceId = ref('')
const expanded = ref(0)
const revisions = reactive({ list: [] as VocabRevisionRow[], total: 0, page: 1, size: 20 })

async function loadRevisions(p = 1) {
  revLoading.value = true
  revError.value = ''
  revTraceId.value = ''
  expanded.value = 0
  try {
    const res = await listVocabRevisions({ action: revAction.value, page: p, size: revisions.size })
    revisions.list = res.list
    revisions.total = res.total
    revisions.page = res.page
    revisions.size = res.size
    vocabRevision.value = res.vocabRevision
  } catch (e) {
    const err = e as ApiError
    revError.value = err.message
    revTraceId.value = err.traceId || ''
    revisions.list = []
    revisions.total = 0
  } finally {
    revLoading.value = false
  }
}

/* ---------- 三个动作共用一张表单 ---------- */

const form = reactive({
  open: false,
  kind: 'confirm' as 'confirm' | 'alias' | 'reject',
  type: 'herb' as VocabKind,
  name: '',
  normName: '',
  aliases: '',
  alias: '',
  canonical: '',
  reason: '',
  submitting: false,
  error: ''
})

function resetForm(kind: 'confirm' | 'alias' | 'reject', type: VocabKind) {
  form.kind = kind
  form.type = type
  form.name = ''
  form.normName = ''
  form.aliases = ''
  form.alias = ''
  form.canonical = ''
  form.reason = ''
  form.submitting = false
  form.error = ''
  form.open = true
}

function openConfirm(name: string, type: VocabKind) {
  resetForm('confirm', type)
  form.name = name
}

/** 从词表本体某一行点「加别名」：别名留空（要输异写），指向该行的规范名。 */
function openAliasFor(item: VocabItem) {
  resetForm('alias', item.kind === '方剂' ? 'formula' : 'herb')
  form.canonical = item.display
}

function openReject(name: string, type: VocabKind) {
  resetForm('reject', type)
  form.name = name
}

function closeForm() {
  if (form.submitting) return
  form.open = false
}

async function submitForm() {
  if (form.submitting) return
  form.error = ''
  form.submitting = true
  try {
    if (form.kind === 'confirm') {
      if (!form.name) {
        form.error = '请填名字'
        return
      }
      const aliases = form.aliases
        .split(/[,，、\s]+/)
        .map((s) => s.trim())
        .filter(Boolean)
      const res = await confirmVocabItem({
        type: form.type,
        name: form.name,
        normName: form.normName || undefined,
        aliases: aliases.length ? aliases : undefined
      })
      toastOk(`已确认「${res.display}」，修订号 #${res.revision}`)
    } else if (form.kind === 'alias') {
      if (!form.alias || !form.canonical) {
        form.error = '别名与规范名都要填'
        return
      }
      const res = await registerVocabAlias({
        type: form.type,
        alias: form.alias,
        canonical: form.canonical
      })
      toastOk(`已登记别名「${res.display}」→「${form.canonical}」，修订号 #${res.revision}`)
    } else {
      if (!form.name) {
        form.error = '请填名字'
        return
      }
      const res = await rejectVocabItem({
        type: form.type,
        name: form.name,
        reason: form.reason || undefined
      })
      toastOk(`已标为噪声「${res.display}」，修订号 #${res.revision}`)
    }
    form.open = false
    await reloadCurrent()
  } catch (e) {
    form.error = (e as ApiError).message
  } finally {
    form.submitting = false
  }
}

/* ---------- 页签与刷新 ---------- */

function switchTab(key: TabKey) {
  if (tab.value === key) return
  tab.value = key
  if (key === 'todo') void loadPending(1)
  else if (key === 'items') void loadItems(1)
  else void loadRevisions(1)
}

function reloadCurrent() {
  if (tab.value === 'todo') return loadPending(pending.page)
  if (tab.value === 'items') return loadItems(items.page)
  return loadRevisions(revisions.page)
}

onMounted(() => loadPending(1))
</script>
