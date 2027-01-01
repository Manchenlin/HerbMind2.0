import { ApiError, post, request, setSession } from './client'

/* ---------- 通用结构 ---------- */
export interface Source {
  bookTitle: string
  chapterTitle: string
  clauseNo: string | null
  quotedFrom: { bookTitle: string; chapterTitle: string; clauseNo: string | null } | null
}

export interface Mention {
  formulaId: string
  name: string
  isPrimary: boolean
}

/* ---------- 鉴权 ---------- */
export interface LoginResult {
  token: string
  tokenType?: string
  expiresAt?: string
  user?: { userId: string; account: string; role: string }
}

/** 先试学习端登录；管理员账号会 2001，再试管理端（学习端接口同样接受管理员 token） */
export async function login(account: string, password: string): Promise<LoginResult> {
  try {
    const data = await post<LoginResult>('/api/app/auth/login', { account, password, grantType: 'password' })
    setSession(data.token, data.user)
    return data
  } catch (e) {
    if (!(e instanceof ApiError) || e.code !== 2001) throw e
    const data = await post<LoginResult>('/api/admin/auth/login', { account, password })
    setSession(data.token, data.user || { account, role: '管理员' })
    return data
  }
}

/** 学习端自助注册（backend3 补的端点），注册成功直接发 token */
export async function register(account: string, password: string): Promise<LoginResult> {
  const data = await post<LoginResult>('/api/app/auth/register', { account, password })
  setSession(data.token, data.user)
  return data
}

/* ---------- 阅读 ---------- */
export interface Book {
  bookId: string
  name: string
  author: string
  dynasty?: string
  edition?: string
}

export interface Chapter {
  id: string
  name: string
  level: number
  seq: number
  children: Chapter[]
}

export interface Unit {
  id: string
  seq: number
  clauseNo: string | null
  displayText: string
  sourceNature: string | null
  criteriaComplete: boolean
  source: Source
  mentions: Mention[]
}

export interface Page<T> {
  list: T[]
  total: number
  page: number
  size: number
}

export const books = () => request<Book[]>('/api/app/books')
export const chapters = (bookId: string) => request<Chapter[]>(`/api/app/books/${bookId}/chapters`)
export const units = (chapterId: string, page = 1, size = 40) =>
  request<Page<Unit>>(`/api/app/chapters/${chapterId}/units?page=${page}&size=${size}`)

/** 按章全文（FR-210）：本章及全部下级章，先序连续返回；单元带所属章名，供正文插小节标题 */
export interface ChapterUnits {
  bookId: string
  chapterId: string
  name: string
  level: number
  chapterCount: number
  totalUnits: number
  units: Array<Unit & { chapterId: string; chapterTitle: string; chapterLevel: number }>
}

export const chapterUnits = (bookId: string, chapterId: string) =>
  request<ChapterUnits>(`/api/app/books/${bookId}/chapters/${chapterId}/units`)

export const unit = (unitId: string) => request<Unit>(`/api/app/units/${unitId}`)

/* ---------- 检索 ---------- */
export type Scope = 'all' | 'units' | 'formulas' | 'cases'

export interface SearchResult {
  query: string
  scope: Scope
  groups: {
    units: Array<{ unitId: string; displayText: string; sourceNature: string | null; source: Source }>
    formulas: Array<{ formulaId: string; name: string; source: Source }>
    cases: Array<{ caseId: string; unitId: string; displayText: string; source: Source }>
  }
  truncated: { units: boolean; formulas: boolean; cases: boolean }
}

export function search(q: string, scope: Scope = 'all', bookId?: string) {
  const params = new URLSearchParams({ q, scope })
  if (bookId) params.set('bookId', bookId)
  return request<SearchResult>(`/api/app/search?${params.toString()}`)
}

export interface FormulaDetail {
  formulaId: string
  name: string
  bookId: string
  bookTitle: string
  composition: Array<{ herbId: string; name: string; dosageText: string | null }>
  citations: Array<{ unitId: string; displayText: string; source: Source }>
  otherBooks: Array<{
    formulaId: string
    name: string
    bookId: string
    bookTitle: string
    composition: FormulaDetail['composition']
    citations: FormulaDetail['citations']
  }>
}

export const formula = (id: string) => request<FormulaDetail>(`/api/app/formulas/${id}`)

export interface CaseDetail {
  caseId: string
  unitId: string
  displayText: string
  sourceNature: string | null
  source: Source
  formulas: Array<{ formulaId: string; name: string; citations: Array<{ unitId: string; displayText: string; source: Source }> }>
}

export const caseDetail = (id: string) => request<CaseDetail>(`/api/app/cases/${id}`)


/* ================= 学习记录 / 练习 / 复习 / 提问 ================= */
const putJSON = <T>(p: string, body: unknown) => request<T>(p, { method: 'PUT', body: JSON.stringify(body) })
const patchJSON = <T>(p: string, body: unknown) => request<T>(p, { method: 'PATCH', body: JSON.stringify(body) })
const delReq = <T>(p: string) => request<T>(p, { method: 'DELETE' })

export interface UserView {
  userId: string
  account: string
  role: string
}
export const me = () => request<UserView>('/api/app/auth/me')

export interface Favorite {
  id: string
  targetType: string
  targetId: string
  createdAt: string
}
export const favorites = () => request<Favorite[]>('/api/app/favorites')
export const addFavorite = (targetType: string, targetId: string) =>
  request<Favorite>('/api/app/favorites', { method: 'POST', body: JSON.stringify({ targetType, targetId }) })
export const removeFavorite = (id: string) => delReq<{ id: string; deleted: boolean }>(`/api/app/favorites/${id}`)

export interface Note {
  id: string
  targetType: string
  targetId: string
  text: string
  createdAt: string
  updatedAt: string
}
export const notes = () => request<Note[]>('/api/app/notes')
export const addNote = (targetType: string, targetId: string, text: string) =>
  request<Note>('/api/app/notes', { method: 'POST', body: JSON.stringify({ targetType, targetId, text }) })
export const updateNote = (id: string, text: string) => patchJSON<Note>(`/api/app/notes/${id}`, { text })
export const removeNote = (id: string) => delReq<{ id: string; deleted: boolean }>(`/api/app/notes/${id}`)

export const saveProgress = (bookId: string, chapterId: string, unitId: string) =>
  putJSON<{ updatedAt: string }>('/api/app/progress', { bookId, chapterId, unitId })

export interface Progress {
  bookId: string
  chapterId: string
  unitId: string
  updatedAt: string
}

/** 读回最后阅读位置；从未读过返回 null（FR-203、FR-702） */
export const progress = () => request<Progress | null>('/api/app/progress')

/** 每本书各记一份位置（FR-211），按最近更新排序；续读条与书库卡片共用这一份数据 */
export interface BookProgress {
  bookId: string
  bookName: string
  chapterId: string
  chapterName: string
  clauseNo: string | null
  unitId: string
  updatedAt: string
}
export const progressByBooks = () => request<BookProgress[]>('/api/app/progress/books')

/** 内容规模（接入期只读端点，见 docs/05 §10.3） */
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
export const stats = () => request<Stats>('/api/app/stats')

export const clearRecords = () => delReq<{ deleted: Record<string, number> }>('/api/app/me/learning-records')

export interface Question {
  questionId: string
  type: string
  stem: string
  options: Array<{ id: string; text: string }>
  /** 题库＝导入/后台新增的题；生成＝练习时按规则装配（D-108） */
  origin?: '题库' | '生成'
  bookName?: string | null
}
export interface ExerciseResult {
  type: string
  count: number
  questions: Question[]
}
export const makeExercises = (body: { type: string; bookId?: string; chapterId?: string; formulaId?: string; size?: number }) =>
  request<ExerciseResult>('/api/app/exercises', { method: 'POST', body: JSON.stringify(body) })

export interface AnswerResult {
  questionId: string
  correct: boolean
  selectedOptionId: string
  correctOptionId: string
  correctText: string
  evidence: Array<{ unitId: string; displayText: string; source: Source }>
  /** 导入题没有依据单元，改由书目回显（FR-824） */
  bookName?: string | null
  review: { intervalIndex: number; intervalDays: number; dueAt: string } | null
}
export const answerExercise = (id: string, optionId: string) =>
  request<AnswerResult>(`/api/app/exercises/${id}/answer`, { method: 'POST', body: JSON.stringify({ optionId }) })

export interface ReviewItem {
  reviewItemId: string
  objectType: string
  objectId: string
  intervalIndex: number
  intervalDays: number
  dueAt: string
  source: Source | null
  /** 复习对象是导入题时回显书目（FR-824） */
  bookName?: string | null
  question: Question | null
}
export const reviewsDue = (limit = 20) =>
  request<{ list: ReviewItem[]; count: number }>(`/api/app/reviews/due?limit=${limit}`)
export const reviewsSummary = () => request<{ dueCount: number; streakDays: number }>('/api/app/reviews/summary')

export interface WrongAnswer {
  questionId: string
  type: string
  stem: string
  wrongCount: number
  lastWrongAt: string
  unitId?: string | null
  displayText?: string | null
  /** 导入题无依据单元，改由书目回显（FR-824） */
  bookName?: string | null
  source?: Source | null
}
export const wrongAnswers = (page = 1) => request<Page<WrongAnswer>>(`/api/app/wrong-answers?page=${page}`)

export interface AskResult {
  status: 'answered' | 'refused' | 'degraded'
  answer: { segments: Array<{ text: string; citations: Array<{ unitId: string; bookTitle: string; chapterTitle: string; clauseNo: string | null }> }> } | null
  sources: Array<{ unitId: string; displayText: string; source: Source }>
  notice: string | null
  gapId: string | null
  generation: {
    channel: 'grounded' | 'model' | null
    model: string | null
    disclaimer: string | null
    externalSources: Array<{ title: string; url: string }>
  }
}
export const ask = (body: { question: string; anchor?: { unitId?: string; bookId?: string } }) =>
  request<AskResult>('/api/app/ask', { method: 'POST', body: JSON.stringify(body) })
export const reportGap = (body: { questionText: string; bookId?: string }) =>
  request<{ gapId: string; status: string; checkStatus: string; queuedAt: string }>('/api/app/gaps', {
    method: 'POST',
    body: JSON.stringify(body)
  })
