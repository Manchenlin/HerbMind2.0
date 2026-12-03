import { listBooks, getChapters, createExercises, answerExercise, type Question } from './v3'

/**
 * 练习适配层（2026-12-03 切到新后端 backend3_0）
 *
 * 旧后端：/api/biz/train/**（会话制，4 类题：辨方/组成/归章/归书，主观题按规则评分）
 * 新后端：POST /app/exercises 出题 + POST /app/exercises/{id}/answer 判分
 *         3 类题：选择题 / 组成匹配 / 类方比较，判分是「选项对错」，没有主观评分与雷达报告。
 *
 * 这里把「一次出题」映射成旧视图认识的 PracticeQuestion，判分映射成 AnswerScore。
 * 盲盒 / 背诵 / 评分报告新后端没有 → 明确报错，不静默失败。
 */

export interface BankQuestion {
  id: string
  title: string
  symptom: string
  types: string[]
}

export interface NodeOption {
  id: string
  title: string
  formulaCount: number
  practiced: boolean
  questions: BankQuestion[]
}

export interface BookOption {
  id: string
  title: string
  nodes: NodeOption[]
}

export interface RecentItem {
  sessionId: string
  nodeTitle: string
  mode: string
  time: string
  score: number | null
  durationSeconds: number
  inWrongBook: boolean
}

export interface TrainOptions {
  books: BookOption[]
  modes: string[]
  recent: RecentItem[]
}

export interface ChoiceOption {
  key: string
  text: string
}

export interface PracticeQuestion {
  sessionId: string
  index: number
  total: number
  nodeId: string
  nodeTitle: string
  bookTitle: string
  caseId: string
  symptoms: string
  signs: string
  hint: string
  questionType?: string
  stem?: string
  given?: string
  options?: ChoiceOption[]
}

/** 四类选择题题型（新后端只区分「选择题 / 组成匹配 / 类方比较」，归章与归书退化为选择题） */
export const QUESTION_TYPES = [
  { code: 'formula', label: '辨方题', desc: '据症象选方剂', icon: '方' },
  { code: 'herb', label: '组成题', desc: '据方名选药味', icon: '药' },
  { code: 'node', label: '归章题', desc: '据方名选章节', icon: '章' },
  { code: 'book', label: '归书题', desc: '据方名选经典', icon: '经' }
] as const

export interface HerbItem {
  herb: string
  dose: number | null
  unit: string
}

export interface SubmitAnswerReq {
  sessionId: string
  choice?: string
  syndrome?: string
  treatment?: string
  prescription?: HerbItem[]
}

export interface AnswerScore {
  answerId: string
  total: number
  syndromeScore: number
  formulaScore: number
  treatmentScore: number
  hit: string[]
  miss: string[]
  extra: string[]
  refText: string
  scoredBy: string
  correct?: boolean
  correctAnswer?: string
  analysis?: string
}

/* ============================== 内部：题目缓存 ============================== */

/** 出题与判分之间要记住选项 id ↔ 文本，判分只接受 optionId */
const questionCache = new Map<string, Question>()

/** 旧题型 code → 新后端题型 */
function toV3Type(code: string): string {
  if (code === 'herb') return '组成匹配'
  return '选择题'
}

/* ============================== 接口 ============================== */

/** 练习台选项：可练的书 / 章节 + 可用题型 */
export async function getTrainOptions(): Promise<TrainOptions> {
  const books = await listBooks()
  const out: BookOption[] = []
  for (const b of books) {
    const chapters = await getChapters(b.bookId).catch(() => [])
    // 新后端是两级章节树：有子节点的父节点不直接出题，用叶子节点练
    const flat: Array<{ id: string; name: string }> = []
    for (const c of chapters) {
      if (c.children?.length) {
        for (const s of c.children) flat.push({ id: s.id, name: s.name })
      } else {
        flat.push({ id: c.id, name: c.name })
      }
    }
    out.push({
      id: b.bookId,
      title: b.name,
      nodes: flat.map((c) => ({
        id: c.id,
        title: c.name,
        formulaCount: 0,
        practiced: false,
        questions: []
      }))
    })
  }
  return { books: out, modes: QUESTION_TYPES.map((t) => t.label), recent: [] }
}

/** 开练习：出一题（size=1）并映射成旧视图认识的题面 */
export async function startSession(
  nodeRef: string,
  qtype: string,
  formulaId?: string
): Promise<PracticeQuestion> {
  const res = await createExercises({
    type: toV3Type(qtype),
    chapterId: nodeRef,
    formulaId,
    size: 1
  })
  const q = res.questions?.[0]
  if (!q) throw new Error('所选范围内暂时凑不出题（3002），换个章节试试')

  questionCache.set(q.questionId, q)

  return {
    sessionId: q.questionId,
    index: 1,
    total: res.count ?? 1,
    nodeId: nodeRef,
    nodeTitle: '',
    bookTitle: '',
    caseId: '',
    symptoms: q.stem,
    signs: '',
    hint: '',
    questionType: qtype,
    stem: q.stem,
    options: (q.options ?? []).map((o) => ({ key: o.id, text: o.text }))
  }
}

/** 提交作答 → 判分（选项文本 → optionId → 后端） */
export async function submitAnswer(payload: SubmitAnswerReq): Promise<AnswerScore> {
  const q = questionCache.get(payload.sessionId)
  if (!q) throw new Error('题目已失效，请重新出题（3005）')

  const opt =
    q.options.find((o) => o.text === payload.choice) ?? q.options.find((o) => o.id === payload.choice)
  if (!opt) throw new Error('没找到所选项，请重新选择')

  const r = await answerExercise(q.questionId, opt.id)

  return {
    answerId: r.questionId,
    total: r.correct ? 100 : 0,
    syndromeScore: 0,
    formulaScore: r.correct ? 100 : 0,
    treatmentScore: 0,
    hit: [],
    miss: [],
    extra: [],
    refText: (r.evidence ?? []).map((e) => e.displayText).join('\n'),
    scoredBy: 'choice',
    correct: r.correct,
    correctAnswer: r.correctText,
    analysis: r.review
      ? `已加入复习：${r.review.intervalDays} 天后再练（第 ${r.review.intervalIndex + 1} 档）`
      : '已掌握，本轮不再安排复习'
  }
}

/* --------------------------- 案例盲盒（新后端无） --------------------------- */

export interface Blindbox {
  caseId: string
  title: string
  illness: string
  exam: string
  nodeId: string
  nodeTitle: string
  bookTitle: string
  formulaId: string
  drawnCount: number
  avgScore: number | null
}

export interface BlindboxAnswer {
  formulaName: string
  syndromeText: string
  efficacy: string
  prescription: string[]
  refText: string
}

export function drawBlindbox(): Promise<Blindbox> {
  return Promise.reject(new Error('新后端未提供案例盲盒接口'))
}

export function revealBlindbox(_caseId: string, _formulaId?: string): Promise<BlindboxAnswer> {
  return Promise.reject(new Error('新后端未提供案例盲盒接口'))
}

/* --------------------------- 背诵打卡（新后端无） --------------------------- */

export interface ReciteItem {
  quoteId: string
  articleNo: string | null
  classicName: string
  content: string
  plainText: string | null
  hint: string
  charCount: number
  due: boolean
  lastResult: string | null
  reviewLabel: string | null
}

export interface ReciteData {
  items: ReciteItem[]
  stats: { total: number; due: number; mastered: number; streak: number }
}

export interface ReciteResult {
  score: number
  level: string
  matched: string[]
  missed: string[]
  standard: string
  nextReviewLabel: string
  mastered: boolean
  scoredBy: string
}

export function getRecite(): Promise<ReciteData> {
  return Promise.reject(new Error('新后端未提供背诵打卡接口'))
}

export function submitRecite(_payload: { quoteId: string; text: string }): Promise<ReciteResult> {
  return Promise.reject(new Error('新后端未提供背诵打卡接口'))
}

/* --------------------------- 评分报告（新后端无） --------------------------- */

export interface ReportRadar {
  key: string
  label: string
  value: number
}

export interface Report {
  answerId: string
  sessionId: string
  nodeTitle: string
  bookTitle: string
  formulaName: string
  caseId: string | null
  submittedLabel: string
  durationSeconds: number
  total: number
  syndromeScore: number
  formulaScore: number
  treatmentScore: number
  hit: string[]
  miss: string[]
  extra: string[]
  refText: string
  userSyndrome: string
  userTreatment: string
  userPrescription: string[]
  scoredBy: string
  radar: ReportRadar[]
}

export function getReport(_answerId: string): Promise<Report> {
  return Promise.reject(new Error('新后端未提供评分报告接口（判分结果已随作答响应返回）'))
}
