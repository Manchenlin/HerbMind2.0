/**
 * 管理端 19 个接口（03_后端接口文档 §3）
 *
 * 只封装后端**真实存在**的方法；文档里没有的一律不造。
 * 字段名与文档逐字对齐（含后端拼写，如 `naturePrefillRate`）。
 */
import {
  http,
  request,
  setSession,
  clearSession,
  getUser,
  getToken,
  API_BASE,
  ApiError,
  ERR,
  type AdminUser
} from './client'

/* ────────────────────────── 通用 ────────────────────────── */

/** §1.4 分页外壳 */
export interface Page<T> {
  list: T[]
  total: number
  page: number
  size: number
}

/* ────────────────────────── 3.1 鉴权 ────────────────────────── */

export interface LoginResult {
  token: string
  tokenType: string
  /** 带时区的 ISO-8601，如 2026-12-03T14:20:30+08:00 */
  expiresAt: string
  user: { userId: string; account: string; role: string }
}

/** 3.1.1 管理端登录（匿名） */
export async function login(account: string, password: string): Promise<LoginResult> {
  const res = await http.post<LoginResult>('/admin/auth/login', {
    grantType: 'password',
    account,
    password
  })
  const user: AdminUser = {
    userId: res.user.userId,
    account: res.user.account,
    role: res.user.role,
    expiresAt: res.expiresAt
  }
  setSession(res.token, user)
  return res
}

/** 3.1.2 管理端登出：把当前令牌写入吊销表，之后再用即 401 */
export async function logout(): Promise<void> {
  try {
    await http.post<null>('/admin/auth/logout')
  } finally {
    clearSession()
  }
}

export { getUser, clearSession }

/* ────────────────────────── 3.2 书目审核 ────────────────────────── */

export type ApplicationStatus = '待审' | '通过' | '驳回'
export type CheckStatus = '待检' | '通过' | '拦截'

/** 2.2.1 申请对象（管理端额外含 applicantId） */
export interface BookApplication {
  applicationId: string
  applicantId?: string
  title: string
  author: string
  dynasty: string | null
  edition: string
  catalog: string
  purpose: string
  status: ApplicationStatus
  rejectReason: string | null
  checkStatus: CheckStatus
  submittedAt: string
  reviewedAt: string | null
  /** 申请携带的书籍原文（FR-831～833）；历史申请没有文件，四项为 null */
  fileName: string | null
  fileSize: number | null
  fileSha256: string | null
  fileUploadedAt: string | null
}

/**
 * 3.2.1 申请队列
 *
 * 默认只返回内容检测通过的申请；`includePending=true` 时把「待检」也一并给出（FR-834）。
 * 检测适配器未接入前，只有带上待检项，管理员才有活可干。
 */
export function listApplications(status?: ApplicationStatus | '', includePending = false) {
  return http.get<BookApplication[]>('/admin/book-applications', { status, includePending })
}

export interface ApproveResult {
  applicationId: string
  status: '通过'
  bookId: string
  bookStatus: string
  /** importNow=true 且导入受理成功时返回（FR-835） */
  importTaskId?: string
  importStatus?: TaskStatus
  /** 审核已通过但导入没受理成功时的原因；不影响审核结论，可到书目页重试（BR-A7、FR-839） */
  importError?: string
}

/**
 * 3.2.2 通过申请（FR-835）
 *
 * @param importNow     通过后直接用申请原文发起导入
 * @param manualConfirm 人工核验确认；申请为「待检」时必填，否则返回 3005（FR-834）
 */
export function approveApplication(
  applicationId: string,
  opts: { importNow?: boolean; manualConfirm?: boolean } = {}
) {
  return request<ApproveResult>(`/admin/book-applications/${encodeURIComponent(applicationId)}/approve`, {
    method: 'POST',
    query: { importNow: opts.importNow ?? false, manualConfirm: opts.manualConfirm ?? false }
  })
}

export interface RejectResult {
  applicationId: string
  status: '驳回'
  rejectReason: string
}

/** 3.2.3 驳回申请（reason 必填；「待检」申请同样要先人工核验，FR-834） */
export function rejectApplication(applicationId: string, reason: string, manualConfirm = false) {
  return request<RejectResult>(`/admin/book-applications/${encodeURIComponent(applicationId)}/reject`, {
    method: 'POST',
    query: { manualConfirm },
    body: { reason }
  })
}

export interface ApplicationImportResult {
  applicationId: string
  bookId: string
  taskId: string
  status: TaskStatus
  idempotent: boolean
  source: ImportSource
  /** 本次底本是否与申请原文一致；null = 无从比较 */
  sameAsApplication: boolean | null
}

/**
 * 3.2.5 已通过申请的补做导入（FR-836／FR-841）
 *
 * 不传文件 = 用申请携带的书籍原文导入；传文件 = 用自己的文件导入，
 * 申请原文保留不动，只回填申请标识供对照。
 */
export function importApplication(applicationId: string, file?: File) {
  const form = new FormData()
  if (file) form.append('file', file)
  return request<ApplicationImportResult>(
    `/admin/book-applications/${encodeURIComponent(applicationId)}/import`,
    { method: 'POST', body: form, timeoutMs: 120_000 }
  )
}

/** 3.2.6 下载申请原文（FR-833）：鉴权端点，不能直接把 URL 塞进 `<a href>` */
export async function downloadApplicationFile(applicationId: string, fileName: string | null): Promise<void> {
  const res = await fetch(`${API_BASE}/admin/book-applications/${encodeURIComponent(applicationId)}/file`, {
    headers: { Authorization: `Bearer ${getToken()}` }
  })
  if (!res.ok) {
    throw new ApiError(ERR.NOT_FOUND, res.status === 404 ? '书籍原文不存在' : '书籍原文下载失败')
  }
  const url = URL.createObjectURL(await res.blob())
  const a = document.createElement('a')
  a.href = url
  a.download = fileName || '书籍原文.docx'
  a.click()
  URL.revokeObjectURL(url)
}

export type BookStatus = '待导入' | '已入库' | '已停用'

/** 3.2.4 书目列表 */
export interface AdminBook {
  bookId: string
  applicationId: string | null
  name: string
  author: string | null
  dynasty: string | null
  edition: string | null
  status: BookStatus
  createdAt: string
}

/* ────────────────────────── 3.6 题目管理（FR-825） ────────────────────────── */

export type QuestionType = '选择题' | '组成匹配' | '类方比较'
export type QuestionStatus = '有效' | '已下架'

export interface AdminQuestion {
  questionId: string
  type: QuestionType
  stem: string
  options: { id: string; text: string }[]
  answerKey: string
  bookId: string | null
  bookName: string | null
  status: QuestionStatus
  attemptCount: number
  /** 无依据单元且无作答才可改题 */
  editable: boolean
  origin: '生成' | '题库'
  createdAt: string
}

export interface QuestionPayload {
  type?: QuestionType
  bookId?: string
  stem: string
  options: { id: string; text: string }[]
  answerKey: string
}

/** 3.6.1 题目列表：书目按 book_id，生成题回退到依据单元所属书；`q` 搜题干 */
export function listQuestions(params: {
  bookId?: string
  type?: QuestionType | ''
  q?: string
  status?: QuestionStatus | ''
  page?: number
  size?: number
}) {
  return http.get<Page<AdminQuestion>>('/admin/questions', {
    bookId: params.bookId || undefined,
    type: params.type || undefined,
    q: params.q || undefined,
    status: params.status || undefined,
    page: params.page ?? 1,
    size: params.size ?? 20
  })
}

/** 3.6.2 新增单题：挂所选书目，不建依据单元 */
export function createQuestion(payload: QuestionPayload) {
  return http.post<{ questionId: string }>('/admin/questions', payload)
}

/** 3.6.3 改题：仅"题库题且无作答"，改后重算指纹 */
export function updateQuestion(questionId: string, payload: QuestionPayload) {
  return http.patch<{ questionId: string; fingerprint: string }>(
    `/admin/questions/${questionId}`,
    payload
  )
}

export function invalidateQuestion(questionId: string) {
  return http.post<{ questionId: string; status: QuestionStatus }>(
    `/admin/questions/${questionId}/invalidate`
  )
}

export function restoreQuestion(questionId: string) {
  return http.post<{ questionId: string; status: QuestionStatus }>(
    `/admin/questions/${questionId}/restore`
  )
}

/** 3.6.4 删除：无作答物理删；有作答自动降为下架并回传原因 */
export function deleteQuestion(questionId: string) {
  return http.del<{ questionId: string; action: '已删除' | '已下架'; reason: string | null }>(
    `/admin/questions/${questionId}`
  )
}

export function listBooks(status?: BookStatus | '') {
  return http.get<AdminBook[]>('/admin/books', { status })
}

/** 手工补录待导入书目（接入期端点，见 docs/05 §10.3「书目补充」） */
export function createBook(body: { name: string; author: string; dynasty?: string; edition: string }) {
  return http.post<AdminBook>('/admin/books', body)
}

/* ─────────────── 3.2.4b 删除书目（v1.9，FR-820） ─────────────── */

export interface BookDeletionResult {
  bookId: string
  bookName: string
  /** 本次各表删除行数，用于提示"删掉了什么" */
  deleted: {
    units: number
    formulas: number
    tasks: number
    favorites: number
    notes: number
  }
}

/**
 * 删除书目及其全部内容：书、章节、单元、方剂与组成、生成过的题目、导入任务，
 * 以及他人收藏／笔记里指向这些对象的行一并清掉；词表与审计保留。
 * 有未收尾的导入任务时返回 3005。
 */
export function deleteBook(bookId: string) {
  return http.del<BookDeletionResult>(`/admin/books/${bookId}`)
}

/* ────────────────────────── 3.3 导入链 ────────────────────────── */

export type TaskStatus =
  | '排队'
  | '解析中'
  | '切分中'
  | '标注中'
  | '质检中'
  | '已完成'
  | '失败'
  | '已取消'

/** 任务列表行（v0.49 新增列表接口）：只带列表页要展示的字段，`bookName` 由后端左连 book 取 */
export interface ImportTaskRow {
  taskId: string
  bookId: string
  bookName: string | null
  status: TaskStatus
  stage: string | null
  errorKind: ErrorKind | null
  source: ImportSource
  applicationId: string | null
  fileName: string | null
  progressDone: number
  progressTotal: number
  attemptCount: number
  createdAt: string | null
  startedAt: string | null
  finishedAt: string | null
}

export type ErrorKind =
  | '质检缺项'
  | '业务校验'
  | '系统错误'
  | '进程中断'
  | '超时'
  | '队列已满'
  | '底本文件已清理'
  | '书目缺失'

/** 3.3.2 任务详情 */
export interface ImportTask {
  taskId: string
  bookId: string
  status: TaskStatus
  stage: string | null
  errorKind: ErrorKind | null
  totalUnits: number
  dedupCount: number
  fragmentCount: number
  naturePrefillRate: number | null
  vocabMatchRate: number | null
  collisionPendingCount: number
  /** 当前阶段已处理数 / 总量（FR-852） */
  progressDone: number
  progressTotal: number
  heartbeatAt: string | null
  cancelRequested: boolean
  attemptCount: number
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
  /** 底本来源：申请 / 手工上传（FR-837） */
  source: ImportSource
  applicationId: string | null
  fileName: string | null
  fileSha256: string | null
  /** 底本格式（FR-821）：md 是主线 */
  sourceFormat?: SourceFormat
  /** 原文一致性校验（FR-822）：null = 不适用／未校验 */
  mdVerified?: boolean | null
  mdAcknowledged?: boolean
}

export type SourceFormat = 'md' | 'docx' | 'txt'

export type ImportSource = '申请' | '手工上传'

export interface CreateTaskResult {
  taskId: string
  status: TaskStatus
  /** true = 同一本书同一份文件重复提交，返回的是原任务 */
  idempotent: boolean
  source: ImportSource
  /** 与申请原文的哈希是否一致；null = 无从比较（没关联申请或申请没带原文） */
  sameAsApplication: boolean | null
}

/**
 * 3.3.1 上传底本并导入（multipart：bookId 或元数据 + file [+ applicationId]）
 *
 * 已改为异步（FR-851）：接口只做校验与落盘，立即返回"排队"；执行进度用
 * {@link getImportTask} 轮询任务详情查看。
 *
 * `applicationId` 是"用自己的文件导入"时的申请对照（FR-841 ②）：只回填来源，不覆盖申请原文。
 * 不给 `bookId` 时改传 `title／author／dynasty／edition`：服务端现场补录一本「待导入」书目再入队（D-104）。
 */
export function createImportTask(
  input: string | { title: string; author: string; dynasty?: string; edition: string },
  file: File,
  applicationId?: string
) {
  const form = new FormData()
  if (typeof input === 'string') {
    form.append('bookId', input)
  } else {
    form.append('title', input.title)
    form.append('author', input.author)
    if (input.dynasty) form.append('dynasty', input.dynasty)
    form.append('edition', input.edition)
  }
  form.append('file', file)
  if (applicationId) form.append('applicationId', applicationId)
  return request<CreateTaskResult & { bookId?: string; bookCreated?: boolean }>('/admin/import-tasks', {
    method: 'POST',
    body: form,
    timeoutMs: 60_000
  })
}

/** 题目导入结果：好题入库、重复跳过、坏题逐条给原因、缺题型显式回报（FR-824）。 */
export interface QuestionImportResult {
  bookId: string
  bookTitle: string
  requestedTypes: string[]
  byType: Record<string, number>
  success: number
  skipped: number
  failed: { type: string; index: number; reason: string }[]
  missingTypes: { type: string; reason: string }[]
}

/**
 * 3.3.6 题目导入（multipart：file + bookId + types）
 *
 * 同步执行、直接入库：不产生导入任务、不写正文单元；题目挂在所选书目上，
 * 判分与复习走题目级对象。坏题跳过不整份回滚，结果里逐条给原因。
 */
export function importQuestions(bookId: string, types: string[], file: File) {
  const form = new FormData()
  form.append('bookId', bookId)
  types.forEach((type) => form.append('types', type))
  form.append('file', file)
  return request<QuestionImportResult>('/admin/questions/import', {
    method: 'POST',
    body: form,
    timeoutMs: 120_000
  })
}

/** 3.3.2 任务列表（v0.49）：按创建时间倒序，`status`／`bookId` 可空不筛 */export function listImportTasks(
  query: { status?: TaskStatus | ''; bookId?: string; page?: number; size?: number } = {}
) {
  return http.get<Page<ImportTaskRow>>('/admin/import-tasks', {
    status: query.status || undefined,
    bookId: query.bookId || undefined,
    page: query.page ?? 1,
    size: query.size ?? 20
  })
}

/** 3.3.4 取消任务（FR-855）：排队立即取消，执行中返回"取消中"，由执行线程在安全点退出 */
export function cancelImportTask(taskId: string) {
  return http.post<{ taskId: string; status: string }>(`/admin/import-tasks/${taskId}/cancel`, {})
}

/** 3.3.2 任务详情（不含 tableCount） */
export function getImportTask(taskId: string) {
  return http.get<ImportTask>(`/admin/import-tasks/${taskId}`)
}

/** 3.3.3 重试失败任务（无请求体） */
export function retryImportTask(taskId: string, acceptMdDiff = false) {
  const query = acceptMdDiff ? '?acceptMdDiff=true' : ''
  return http.post<{ taskId: string; status: TaskStatus }>(
    `/admin/import-tasks/${taskId}/retry${query}`,
    undefined,
    180_000
  )
}

/** 3.3.4 导入报告（含 tableCount 与七项门禁） */
export interface ImportReport extends ImportTask {
  tableCount: number
  collisionGroups: number
  suspendedUnits: number
  insertedUnits: number
  natureCounts: Record<string, number>
  unmatchedFormulas: string[]
  /** 药味口径（v0.51，FR-814）：与队列第四类同源 */
  herbMatchRate: number | null
  herbUnmatchedCount: number
  formulaUnmatchedCount: number
  /** 本任务所用词表修订号（旧任务为 null）与当前修订号 */
  vocabRevision: number | null
  currentVocabRevision: number
  structureWarning: string | null
  /** 底本是否与申请原文一致（FR-841 ⑤）；null = 无从比较 */
  sameAsApplication: boolean | null
  /** 原文一致性校验结果（FR-822）：null = 不适用／未校验，hunks 为差异段 */
  mdVerified: boolean | null
  mdAcknowledged: boolean
  mdDiff: {
    verified: boolean
    mdChars: number
    sourceChars: number
    truncated: boolean
    hunks: Array<{ at: number; before: string; md: string; source: string }>
  } | null
  /** 八项门禁：切分／原文／结构／性质／实体／出处／碰撞／质检 → 结论文本（不是布尔） */
  gates: Record<string, string>
}

export function getImportReport(taskId: string) {
  return http.get<ImportReport>(`/admin/import-tasks/${taskId}/report`)
}

/** 3.3.5 待校对项（v0.51 起四类：性质／实体／药味／碰撞） */
export type ReviewType = 'nature' | 'entity' | 'herb' | 'collision'

export interface ReviewItem {
  type: ReviewType
  /** 中文标签 */
  label: string
  /** 定位串（章名#序号／方名／碰撞两值） */
  ref: string
  /** 摘要，≤60 字 */
  excerpt: string
  /** 为什么进队列 */
  reason: string
  /** 去修正时要用的对象标识（单元／方剂／碰撞） */
  targetId: string
}

export function listReviewItems(
  taskId: string,
  opts: { type?: ReviewType | ''; page?: number; size?: number } = {}
) {
  return http.get<Page<ReviewItem>>(`/admin/import-tasks/${taskId}/review-items`, {
    type: opts.type || undefined,
    page: opts.page ?? 1,
    size: opts.size ?? 20
  })
}

/** 3.3.6 创建抽样 / 3.3.7 查看抽样 */
export interface SamplingSample {
  unitId: string
  chapterId: string
  chapterName: string
  seq: number
  sourceNature: string
}

export interface SamplingTask {
  samplingId: string
  importTaskId: string
  ratio: number
  minCount: number
  sampleCount: number
  errorCount: number
  /** 0～100，两位小数 */
  errorRate: number
  status: '进行中' | '已完成'
  createdAt: string
  finishedAt: string | null
  sample: SamplingSample[]
}

export function createSampling(taskId: string, ratio: number, minCount: number) {
  return http.post<SamplingTask>(`/admin/import-tasks/${taskId}/sampling`, { ratio, minCount })
}

export function getSampling(taskId: string) {
  return http.get<SamplingTask>(`/admin/import-tasks/${taskId}/sampling`)
}

/* ─────────────── 3.3.8 碰撞处置与词表运营（v0.51，FR-812／817） ─────────────── */

export type CollisionAction = '确认合并' | '保留两条' | '判为噪声'

export interface CollisionResolution {
  collisionId: string
  /** 确认重复／确认不同／噪声 */
  verdict: string
  /** 本次补写入库的单元数 */
  insertedUnits: number
  unitIds: string[]
  pendingCollisions: number
}

/** 碰撞处置：处置后挂起单元按载荷补写入库或明确不入库，同一条不能处置两次 */
export function resolveCollision(
  taskId: string,
  collisionId: string,
  action: CollisionAction,
  note?: string
) {
  return http.post<CollisionResolution>(
    `/admin/import-tasks/${taskId}/collisions/${collisionId}/resolve`,
    { action, note }
  )
}

export type VocabKind = 'herb' | 'formula'

export interface VocabItem {
  itemId: string
  /** 方剂／药味／停用 */
  kind: string
  display: string
  normName: string
  /** 非空表示这是一条别名，指向该规范实体 */
  canonicalId: string | null
  /** 别名指向的规范名（显示的用这个，别拿 id 猜） */
  canonicalDisplay: string | null
  inVocab: boolean
  status: 'active' | 'stopped'
  /** 种子／在线确认／批量 */
  source: string
  revision: number
}

export interface VocabItemPage {
  list: VocabItem[]
  total: number
  page: number
  size: number
  vocabRevision: number
}

export function listVocabItems(
  opts: {
    /** 「停用」是单独的类别（停用名单），不是状态 */
    kind?: VocabKind | '停用' | ''
    status?: 'active' | 'stopped' | ''
    q?: string
    page?: number
    size?: number
  } = {}
) {
  return http.get<VocabItemPage>('/admin/vocab-items', {
    kind: opts.kind || undefined,
    status: opts.status || undefined,
    q: opts.q || undefined,
    page: opts.page ?? 1,
    size: opts.size ?? 20
  })
}

export interface VocabActionResult {
  revision: number
  itemId: string
  kind: string
  display: string
  normName: string
  aliases: string[]
}

/** 确认新实体：同一归一值只能有一条规范名（BR-W1），重复入表返回 3004 */
export function confirmVocabItem(payload: {
  type: VocabKind
  name: string
  normName?: string
  aliases?: string[]
}) {
  return http.post<VocabActionResult>('/admin/vocab-items/confirm', payload)
}

/** 登记别名：只建立指向、不新增实体；指向自身 1001，规范名不存在 3001 */
export function registerVocabAlias(payload: { type: VocabKind; alias: string; canonical: string }) {
  return http.post<VocabActionResult>('/admin/vocab-aliases', payload)
}

/** 标为噪声：写入停用，下轮不再进队列，且不会被词表种子复活 */
export function rejectVocabItem(payload: { type: VocabKind; name: string; reason?: string }) {
  return http.post<VocabActionResult>('/admin/vocab-items/reject', payload)
}

/** 待办三类：药味未匹配／方名未确认／碰撞挂起 */
export type VocabPendingType = 'herb' | 'formula' | 'collision'

/**
 * 一条待办。
 *
 * 药味与方名带的是"名字"（`name`），可直接拿去确认／登记别名／标为噪声；
 * 碰撞带的是 `taskId`，处置要回导入任务里做（补写入库得靠导入时存下的正文）。
 */
export interface VocabPendingItem {
  type: VocabPendingType
  /** 中文标签 */
  label: string
  /** 可操作的名字；碰撞为 null */
  name: string | null
  /** 展示串（药味带出现次数，碰撞是两个显示值） */
  ref: string
  /** 出处示例或原文摘录 */
  excerpt: string
  reason: string
  /** 去处置要用的对象标识（药味 id／方剂 id／碰撞 id） */
  targetId: string
  /** 出现次数（药味＝被引用次数，方名＝出现在几本书，碰撞＝1） */
  occurrences: number
  bookCount: number
  /** 出处定位：书、章、条号（照着能翻回原文；碰撞只有书名） */
  bookName: string | null
  chapterName: string | null
  clauseNo: string | null
  /** 碰撞挂着的那次导入任务；其它两类为 null */
  taskId: string | null
  bookId: string | null
}

export interface VocabPendingPage {
  list: VocabPendingItem[]
  total: number
  page: number
  size: number
  /** 三类各自多少条，页签角标用 */
  counts: Record<VocabPendingType, number>
}

/** 跨全库的待办（现查，不落队列：词表一确认，下次查询就少一条） */
export function listVocabPending(
  opts: { type?: VocabPendingType | ''; page?: number; size?: number } = {}
) {
  return http.get<VocabPendingPage>('/admin/vocab-pending', {
    type: opts.type || undefined,
    page: opts.page ?? 1,
    size: opts.size ?? 20
  })
}

export interface VocabRevisionRow {
  revision: number
  /** 确认新实体／登记别名／标为噪声／种子合并 */
  action: string
  /** 形如 `herb:黄芪` */
  target: string | null
  actorId: string | null
  actorAccount: string | null
  detail: Record<string, unknown> | null
  createdAt: string
}

export interface VocabRevisionPage {
  list: VocabRevisionRow[]
  total: number
  page: number
  size: number
  /** 当前修订号 */
  vocabRevision: number
}

/** 变更流水：谁、何时、动了哪条、修订号涨到几（只增不改，按修订号倒序） */
export function listVocabRevisions(opts: { action?: string; page?: number; size?: number } = {}) {
  return http.get<VocabRevisionPage>('/admin/vocab-revisions', {
    action: opts.action || undefined,
    page: opts.page ?? 1,
    size: opts.size ?? 20
  })
}

/* ────────────────────────── 3.4 单元修正 ────────────────────────── */

export type SourceNature = '典籍原文' | '注释' | '教学论述' | '医案' | '其他（非正文）'

export const SOURCE_NATURES: SourceNature[] = ['典籍原文', '注释', '教学论述', '医案', '其他（非正文）']

export interface UnitPatch {
  sourceNature?: SourceNature
  chapterId?: string
  seq?: number
}

export interface UnitPatchResult {
  unitId: string
  chapterId: string
  seq: number
  sourceNature: string
  criteriaComplete: boolean
  /** 实际变化的字段名数组；空数组表示无变化、不写留痕 */
  changed: string[]
}

/** 3.4.1 修正单元（三项至少给一项；只改正文以外的属性） */
export function patchUnit(unitId: string, patch: UnitPatch) {
  return http.patch<UnitPatchResult>(`/admin/units/${unitId}`, patch)
}

/* ────────────────────────── 3.5 治理 ────────────────────────── */

export type GapStatus = '待处理' | '已补' | '不可补'

export interface Gap {
  gapId: string
  questionText: string
  bookId: string | null
  bookTitle: string | null
  checkStatus: string
  status: GapStatus
  queuedAt: string
  handler: string | null
  handledAt: string | null
  handleResult: string | null
  overdue: boolean
}

/** 3.5.1 缺口列表 */
export function listGaps(opts: { status?: GapStatus | ''; overdue?: boolean | '' } = {}) {
  return http.get<Gap[]>('/admin/gaps', {
    status: opts.status ?? undefined,
    overdue: opts.overdue === '' || opts.overdue === undefined ? undefined : String(opts.overdue)
  })
}

/** 3.5.3 处理缺口（status 只能 已补／不可补；result 必填） */
export function handleGap(gapId: string, status: '已补' | '不可补', result: string) {
  return http.patch<Gap>(`/admin/gaps/${gapId}`, { status, result })
}

export type ConflictStatus = '已检出' | '已确认差异' | '已修正' | '已驳回'

export interface Conflict {
  conflictId: string
  entityType: string
  entityId: string
  entityName: string
  field: string
  /** 与 sources 一一对应且等长；后端不提供"胜出值" */
  values: string[]
  sources: string[]
  status: ConflictStatus
  createdAt: string
  handler: string | null
  handledAt: string | null
  handleResult: string | null
  overdue: boolean
}

/** 3.5.2 冲突列表 */
export function listConflicts(opts: { status?: ConflictStatus | ''; overdue?: boolean | '' } = {}) {
  return http.get<Conflict[]>('/admin/conflicts', {
    status: opts.status ?? undefined,
    overdue: opts.overdue === '' || opts.overdue === undefined ? undefined : String(opts.overdue)
  })
}

/** 3.5.4 处理冲突（status 只能 已确认差异／已修正／已驳回；result 必填） */
export function handleConflict(
  conflictId: string,
  status: '已确认差异' | '已修正' | '已驳回',
  result: string
) {
  return http.patch<Conflict>(`/admin/conflicts/${conflictId}`, { status, result })
}

/* ────────────────────────── 3.6 审计日志 ────────────────────────── */

export interface AuditLog {
  logId: string
  actorId: string | null
  actorAccount: string | null
  action: string
  targetType: string | null
  targetId: string | null
  resultSummary: string
  detail: Record<string, unknown> | null
  createdAt: string
}

export interface AuditQuery {
  actorId?: string
  action?: string
  targetType?: string
  targetId?: string
  /** 带时区的 ISO-8601，格式错报 1001 */
  from?: string
  to?: string
  page?: number
  size?: number
}

/** 3.6.1 审计查询（全部参数可选，多条件同时满足才命中） */
export function listAuditLogs(query: AuditQuery) {
  return http.get<Page<AuditLog>>('/admin/audit-logs', {
    actorId: query.actorId,
    action: query.action,
    targetType: query.targetType,
    targetId: query.targetId,
    from: query.from,
    to: query.to,
    page: query.page ?? 1,
    size: query.size ?? 20
  })
}
