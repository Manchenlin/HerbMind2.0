import request from '../request'

/**
 * 新后端（backend3_0）API 层 —— 对应《03_后端接口文档_前端接入版》v1.0
 *
 * 与旧后端（/api/biz/** BFF）的区别：
 * - 路径：学习者 /api/app/**（30 个）、管理员 /api/admin/**（19 个）
 * - 鉴权：Authorization: Bearer <token>，角色值只有「学习者」「管理员」
 * - 外壳：{ code, msg, data }，HTTP 200 不代表成功，一律以 code 为准
 * - 错误码：1001 参数 / 1002 分页 / 2001 未登录 / 2002 无权 / 3001 不存在
 *   / 3002 无可抽 / 3003 内容安全 / 3004 重复 / 3005 状态不允许 / 5001 内部 / 5002 依赖
 *
 * request.ts 已统一处理外壳与 401/403，这里只负责路径与类型。
 */

/* ============================== 公共类型 ============================== */

/** 统一分页结构 */
export interface PageResult<T> {
  list: T[]
  total: number
  page: number
  size: number
}

/** 出处块（阅读 / 检索 / 练习 / 提问共用）；clauseNo、quotedFrom 可能为 null */
export interface Source {
  bookTitle: string | null
  chapterTitle: string | null
  clauseNo: string | null
  quotedFrom?: { bookTitle: string; chapterTitle: string; clauseNo: string } | null
}

/** 单元里命中的方 */
export interface Mention {
  formulaId: string
  name: string
  isPrimary: boolean
}

/** 题目（出题与待复习共用，绝不含答案） */
export interface Question {
  questionId: string
  type: string
  stem: string
  options: Array<{ id: string; text: string }>
}

/* ============================== 鉴权 ============================== */

export interface LoginUser {
  userId: string
  account: string
  /** 学习者 / 管理员 */
  role: string
}

export interface LoginResult {
  token: string
  tokenType: string
  expiresAt: string
  user: LoginUser
}

/** 学习者登录（匿名）。账号不存在/口令错/管理员走错入口 → 2001；锁定 → 3005 */
export function appLogin(account: string, password: string) {
  return request.post<unknown, LoginResult>('/app/auth/login', {
    grantType: 'password',
    account,
    password
  })
}

/** 当前学习者 */
export function appMe() {
  return request.get<unknown, LoginUser>('/app/auth/me')
}

/** 管理员登录（匿名） */
export function adminLogin(account: string, password: string) {
  return request.post<unknown, LoginResult>('/admin/auth/login', {
    grantType: 'password',
    account,
    password
  })
}

/** 管理员登出（会把令牌写入吊销表） */
export function adminLogout() {
  return request.post<unknown, null>('/admin/auth/logout')
}

/* ============================== 书目申请 ============================== */

export interface BookApplication {
  applicationId: string
  title: string
  author: string
  dynasty?: string | null
  edition: string
  catalog: string
  purpose: string
  status: string
  rejectReason?: string | null
  checkStatus: string
  submittedAt: string
  reviewedAt?: string | null
  /** 申请携带的书籍原文（FR-831～833）；历史申请没有文件 */
  fileName?: string | null
  fileSize?: number | null
  fileSha256?: string | null
  fileUploadedAt?: string | null
  /** 仅管理端列表返回 */
  applicantId?: string
}

export interface BookApplicationReq {
  title: string
  author: string
  dynasty?: string
  edition: string
  /** 目录已由书籍原文（docx 自带）承担，不再要求填写（D-104） */
  catalog?: string
  purpose: string
}

/** 提交书目申请：multipart，必填书籍原文（.docx，≤20MB，FR-831）；目录字段已取消（D-104） */
export function submitBookApplication(body: BookApplicationReq, file: File) {
  const form = new FormData()
  Object.entries(body).forEach(([key, value]) => {
    if (value !== undefined && value !== null) form.append(key, String(value))
  })
  form.append('file', file)
  return request.post<unknown, BookApplication>('/app/book-applications', form, { timeout: 120000 })
}

/** 下载本人申请的书籍原文（FR-833）：走鉴权端点，响应是文件流 */
export function downloadMyApplicationFile(applicationId: string) {
  return request.get<unknown, Blob>(
    `/app/book-applications/${encodeURIComponent(applicationId)}/file`,
    { responseType: 'blob' }
  )
}

/** 我的申请（不含 applicantId） */
export function myBookApplications() {
  return request.get<unknown, BookApplication[]>('/app/book-applications/mine')
}

/* ============================== 阅读 ============================== */

export interface BookItem {
  bookId: string
  name: string
  author: string
  dynasty?: string | null
  edition?: string | null
}

export interface ChapterNode {
  id: string
  name: string
  /** 1 章/篇、2 节、3 小节 */
  level: number
  seq: number
  children: ChapterNode[]
}

export interface UnitItem {
  id: string
  seq: number
  clauseNo?: string | null
  displayText: string
  sourceNature?: string | null
  criteriaComplete: boolean
  source: Source
  mentions: Mention[]
}

export interface UnitDetail extends UnitItem {
  bookId: string
  chapterId: string
}

/** 书目列表（只返回已入库书目） */
export function listBooks() {
  return request.get<unknown, BookItem[]>('/app/books')
}

/** 内容规模统计（首页卡片用；后端为接入期新增的只读端点） */
export interface Stats {
  books: number
  chapters: number
  units: number
  clauses: number
  formulas: number
  herbs: number
  compositions: number
  cases: number
}

export function getStats() {
  return request.get<unknown, Stats>('/app/stats')
}

/** 章节树 */
export function getChapters(bookId: string) {
  return request.get<unknown, ChapterNode[]>(
    `/app/books/${encodeURIComponent(bookId)}/chapters`
  )
}

/** 章节正文分页：page 从 1 起，size 1~40，默认 40 */
export function getChapterUnits(chapterId: string, page = 1, size = 40) {
  return request.get<unknown, PageResult<UnitItem>>(
    `/app/chapters/${encodeURIComponent(chapterId)}/units`,
    { params: { page, size } }
  )
}

/** 单元详情（比分页项多 bookId、chapterId） */
export function getUnit(unitId: string) {
  return request.get<unknown, UnitDetail>(`/app/units/${encodeURIComponent(unitId)}`)
}

/* ============================== 检索 ============================== */

export type SearchScope = 'all' | 'units' | 'formulas' | 'cases'

export interface SearchResult {
  query: string
  scope: string
  groups: {
    units: Array<{ unitId: string; displayText: string; sourceNature?: string | null; source: Source }>
    formulas: Array<{ formulaId: string; name: string; source: Source }>
    cases: Array<{ caseId: string; unitId: string; displayText: string; source: Source }>
  }
  truncated: { units: boolean; formulas: boolean; cases: boolean }
}

/** 统一检索（每组上限 20，超出 truncated=true） */
export function search(q: string, scope: SearchScope = 'all', bookId?: string) {
  return request.get<unknown, SearchResult>('/app/search', { params: { q, scope, bookId } })
}

export interface FormulaGroup {
  bookId: string
  bookTitle: string
  items: Array<{ formulaId: string; name: string; source: Source }>
}

/** 按方名或药味查方（二选一，都给或都不给 → 1001） */
export function findFormulas(params: { name?: string; herb?: string }) {
  return request.get<unknown, {
    query: string
    herb: { herbId: string; name: string } | null
    groups: FormulaGroup[]
    truncated: boolean
  }>('/app/formulas', { params })
}

export interface FormulaComposition {
  herbId: string
  name: string
  /** 原量直出（如「三两」「12g」），前端不做换算 */
  dosageText: string | null
}

export interface FormulaDetail {
  formulaId: string
  name: string
  bookId: string
  bookTitle: string
  composition: FormulaComposition[]
  citations: Array<{ unitId: string; displayText: string; source: Source }>
  otherBooks: Array<{
    formulaId: string
    name: string
    bookId: string
    bookTitle: string
    composition: FormulaComposition[]
    citations: Array<{ unitId: string; displayText: string; source: Source }>
  }>
}

/** 方剂详情 */
export function getFormula(formulaId: string) {
  return request.get<unknown, FormulaDetail>(`/app/formulas/${encodeURIComponent(formulaId)}`)
}

export interface FormulaCompare {
  formulas: Array<{ formulaId: string; name: string; bookId: string; bookTitle: string; source: Source }>
  rows: Array<{
    herbId: string
    name: string
    shared: boolean
    cells: Array<{ formulaId: string; present: boolean; dosageText: string | null }>
  }>
}

/** 类方比较（ids 2~4 个，不能重复） */
export function compareFormulas(ids: string[]) {
  return request.post<unknown, FormulaCompare>('/app/formulas/compare', { ids })
}

export interface CaseDetail {
  caseId: string
  unitId: string
  displayText: string
  sourceNature?: string | null
  source: Source
  formulas: Array<{
    formulaId: string
    name: string
    citations: Array<{ unitId: string; displayText: string; source: Source }>
  }>
}

/** 医案详情 */
export function getCase(caseId: string) {
  return request.get<unknown, CaseDetail>(`/app/cases/${encodeURIComponent(caseId)}`)
}

/** 某方的相关医案（上限 50） */
export function getCasesByFormula(formulaId: string) {
  return request.get<unknown, {
    formula: { formulaId: string; name: string }
    cases: Array<{
      caseId: string
      unitId: string
      displayText: string
      sourceNature?: string | null
      source: Source
      formulas: Array<{ formulaId: string; name: string }>
    }>
    truncated: boolean
  }>('/app/cases', { params: { formulaId } })
}

/* ============================== 练习与复习 ============================== */

export interface ExerciseReq {
  /** 选择题 / 组成匹配 / 类方比较 */
  type: string
  bookId?: string
  chapterId?: string
  formulaId?: string
  /** 1~20，默认 10 */
  size?: number
}

/** 出题（响应里绝不含答案） */
export function createExercises(body: ExerciseReq) {
  return request.post<unknown, { type: string; count: number; questions: Question[] }>(
    '/app/exercises',
    body
  )
}

export interface AnswerResult {
  questionId: string
  correct: boolean
  selectedOptionId: string
  correctOptionId: string
  correctText: string
  evidence: Array<{ unitId: string; displayText: string; source: Source }>
  review: {
    objectType: string
    objectId: string
    intervalIndex: number
    intervalDays: number
    dueAt: string
  } | null
}

/** 判分 */
export function answerExercise(questionId: string, optionId: string) {
  return request.post<unknown, AnswerResult>(
    `/app/exercises/${encodeURIComponent(questionId)}/answer`,
    { optionId }
  )
}

export interface ReviewItem {
  reviewItemId: string
  objectType: string
  objectId: string
  intervalIndex: number
  intervalDays: number
  dueAt: string
  source: Source | null
  question: Question | null
}

/** 今日待复习（limit 1~50，默认 20） */
export function reviewsDue(limit = 20) {
  return request.get<unknown, { list: ReviewItem[]; count: number }>('/app/reviews/due', {
    params: { limit }
  })
}

/** 复习概览 */
export function reviewsSummary() {
  return request.get<unknown, { dueCount: number; streakDays: number }>('/app/reviews/summary')
}

export interface WrongAnswer {
  questionId: string
  type: string
  stem: string
  wrongCount: number
  lastWrongAt: string
  unitId?: string | null
  displayText?: string | null
  source?: Source | null
}

/** 错题本（每页固定 20） */
export function wrongAnswers(page = 1) {
  return request.get<unknown, PageResult<WrongAnswer>>('/app/wrong-answers', { params: { page } })
}

/* ============================== 学习记录 ============================== */

/** 保存阅读进度 */
export function saveProgress(body: { bookId: string; chapterId: string; unitId: string }) {
  return request.put<unknown, { bookId: string; chapterId: string; unitId: string; updatedAt: string }>(
    '/app/progress',
    body
  )
}

export interface FavoriteItem {
  id: string
  targetType: string
  targetId: string
  createdAt: string
}

export function listFavorites() {
  return request.get<unknown, FavoriteItem[]>('/app/favorites')
}

/** 新增收藏（重复收藏返回原记录，不报错） */
export function addFavorite(targetType: string, targetId: string) {
  return request.post<unknown, FavoriteItem>('/app/favorites', { targetType, targetId })
}

export function removeFavorite(id: string) {
  return request.delete<unknown, { id: string; deleted: boolean }>(
    `/app/favorites/${encodeURIComponent(id)}`
  )
}

export interface NoteItem {
  id: string
  targetType: string
  targetId: string
  text: string
  createdAt: string
  updatedAt: string
}

export function listNotes() {
  return request.get<unknown, NoteItem[]>('/app/notes')
}

export function addNote(body: { targetType: string; targetId: string; text: string }) {
  return request.post<unknown, NoteItem>('/app/notes', body)
}

export function updateNote(id: string, text: string) {
  return request.patch<unknown, NoteItem>(`/app/notes/${encodeURIComponent(id)}`, { text })
}

export function deleteNote(id: string) {
  return request.delete<unknown, { id: string; deleted: boolean }>(
    `/app/notes/${encodeURIComponent(id)}`
  )
}

/** 清空我的学习记录（账号保留） */
export function clearLearningRecords() {
  return request.delete<unknown, {
    deleted: { reviewItems: number; attempts: number; favorites: number; notes: number; progress: number }
  }>('/app/me/learning-records')
}

/* ============================== 提问与缺口 ============================== */

export type AskStatus = 'answered' | 'refused' | 'degraded'

export interface AskResult {
  status: AskStatus
  answer: {
    segments: Array<{
      text: string
      citations: Array<{ unitId: string; bookTitle: string; chapterTitle: string; clauseNo: string | null }>
    }>
  } | null
  sources: Array<{ unitId: string; displayText: string; source: Source }>
  notice: string | null
  gapId: string | null
}

/** 提问（answered 渲染分段；refused 展示 notice + 上报缺口；degraded 展示 notice + sources） */
export function ask(body: {
  question: string
  anchor?: { unitId?: string; bookId?: string }
  clientRequestId?: string
}) {
  return request.post<unknown, AskResult>('/app/ask', body)
}

/** 上报缺口 */
export function reportGap(body: { questionText: string; bookId?: string; clientRequestId?: string }) {
  return request.post<unknown, { gapId: string; status: string; checkStatus: string; queuedAt: string }>(
    '/app/gaps',
    body
  )
}

/* ============================== 管理端 ============================== */

/** 申请队列（只返回内容检测通过的申请） */
export function listBookApplications(status?: string) {
  return request.get<unknown, BookApplication[]>('/admin/book-applications', { params: { status } })
}

/** 通过申请 */
export function approveApplication(id: string) {
  return request.post<unknown, {
    applicationId: string
    status: string
    bookId: string
    bookStatus: string
  }>(`/admin/book-applications/${encodeURIComponent(id)}/approve`)
}

/** 驳回申请 */
export function rejectApplication(id: string, reason: string) {
  return request.post<unknown, { applicationId: string; status: string; rejectReason: string }>(
    `/admin/book-applications/${encodeURIComponent(id)}/reject`,
    { reason }
  )
}

export interface AdminBook {
  bookId: string
  applicationId?: string | null
  name: string
  author: string
  dynasty?: string | null
  edition?: string | null
  /** 待导入 / 已入库 / 已停用 */
  status: string
  createdAt: string
}

/** 管理端书目列表 */
export function listAdminBooks(status?: string) {
  return request.get<unknown, AdminBook[]>('/admin/books', { params: { status } })
}

/**
 * 上传底本并导入（multipart，字段名必须是 bookId 与 file）
 * 同步执行，真实底本可能耗时数十秒 → 超时单独给 180s，不要自己设 Content-Type
 */
export function createImportTask(bookId: string, file: File) {
  const form = new FormData()
  form.append('bookId', bookId)
  form.append('file', file)
  return request.post<unknown, { taskId: string; status: string; idempotent: boolean }>(
    '/admin/import-tasks',
    form,
    { timeout: 180000 }
  )
}

export interface ImportTask {
  taskId: string
  bookId: string
  status: string
  stage?: string | null
  errorKind?: string | null
  totalUnits?: number
  dedupCount?: number
  fragmentCount?: number
  naturePrefillRate?: number | null
  vocabMatchRate?: number | null
  collisionPendingCount?: number
  createdAt?: string
  startedAt?: string | null
  finishedAt?: string | null
}

/** 任务详情（注意：不含 tableCount，表格数在报告里） */
export function getImportTask(id: string) {
  return request.get<unknown, ImportTask>(`/admin/import-tasks/${encodeURIComponent(id)}`)
}

/** 重试失败任务 */
export function retryImportTask(id: string) {
  return request.post<unknown, { taskId: string; status: string }>(
    `/admin/import-tasks/${encodeURIComponent(id)}/retry`
  )
}

export interface ImportReport extends ImportTask {
  tableCount: number
  collisionGroups: number
  suspendedUnits: number
  insertedUnits: number
  natureCounts: Record<string, number>
  unmatchedFormulas: string[]
  structureWarning: string | null
  gates: Record<string, string>
}

/** 导入报告（含七项门禁） */
export function getImportReport(id: string) {
  return request.get<unknown, ImportReport>(`/admin/import-tasks/${encodeURIComponent(id)}/report`)
}

export interface ReviewRow {
  type: 'nature' | 'entity' | 'collision'
  label: string
  ref: string
  excerpt: string
  reason: string
  targetId: string
}

/** 待校对项（type: nature / entity / collision，也接受中文） */
export function getReviewItems(
  id: string,
  params: { type?: string; page?: number; size?: number } = {}
) {
  return request.get<unknown, PageResult<ReviewRow>>(
    `/admin/import-tasks/${encodeURIComponent(id)}/review-items`,
    { params }
  )
}

export interface SamplingResult {
  samplingId: string
  importTaskId: string
  ratio: number
  minCount: number
  sampleCount: number
  errorCount: number
  errorRate: number
  status: string
  createdAt: string
  finishedAt?: string | null
  sample: Array<{
    unitId: string
    chapterId: string
    chapterName: string
    seq: number
    sourceNature?: string | null
  }>
}

/** 创建抽样（ratio 10~100、minCount ≥100） */
export function createSampling(id: string, body: { ratio?: number; minCount?: number } = {}) {
  return request.post<unknown, SamplingResult>(
    `/admin/import-tasks/${encodeURIComponent(id)}/sampling`,
    body
  )
}

/** 查看抽样 */
export function getSampling(id: string) {
  return request.get<unknown, SamplingResult>(`/admin/import-tasks/${encodeURIComponent(id)}/sampling`)
}

/** 修正单元（三项至少给一项） */
export function patchUnit(
  id: string,
  body: { sourceNature?: string; chapterId?: string; seq?: number }
) {
  return request.patch<unknown, {
    unitId: string
    chapterId: string
    seq: number
    sourceNature: string
    criteriaComplete: boolean
    changed: string[]
  }>(`/admin/units/${encodeURIComponent(id)}`, body)
}

export interface GapItem {
  gapId: string
  questionText: string
  bookId?: string | null
  bookTitle?: string | null
  checkStatus: string
  status: string
  queuedAt: string
  handler?: string | null
  handledAt?: string | null
  handleResult?: string | null
  overdue: boolean
}

/** 缺口列表 */
export function listGaps(params: { status?: string; overdue?: boolean } = {}) {
  return request.get<unknown, GapItem[]>('/admin/gaps', { params })
}

export interface ConflictItem {
  conflictId: string
  entityType: string
  entityId: string
  entityName: string
  field: string
  values: unknown
  sources: unknown
  status: string
  createdAt: string
  handler?: string | null
  handledAt?: string | null
  handleResult?: string | null
  overdue: boolean
}

/** 冲突列表（values 与 sources 并列，没有「胜出值」） */
export function listConflicts(params: { status?: string; overdue?: boolean } = {}) {
  return request.get<unknown, ConflictItem[]>('/admin/conflicts', { params })
}

/** 处理缺口（status 只能「已补」/「不可补」，result 必填） */
export function patchGap(id: string, body: { status: string; result: string }) {
  return request.patch<unknown, GapItem>(`/admin/gaps/${encodeURIComponent(id)}`, body)
}

/** 处理冲突（status 只能「已确认差异」/「已修正」/「已驳回」，result 必填） */
export function patchConflict(id: string, body: { status: string; result: string }) {
  return request.patch<unknown, ConflictItem>(`/admin/conflicts/${encodeURIComponent(id)}`, body)
}

export interface AuditLog {
  logId: string
  actorId?: string | null
  actorAccount?: string | null
  action: string
  targetType?: string | null
  targetId?: string | null
  resultSummary: string
  detail?: unknown
  createdAt: string
}

/** 审计查询（from/to 必须带时区） */
export function listAuditLogs(params: {
  actorId?: string
  action?: string
  targetType?: string
  targetId?: string
  from?: string
  to?: string
  page?: number
  size?: number
} = {}) {
  return request.get<unknown, PageResult<AuditLog>>('/admin/audit-logs', { params })
}
