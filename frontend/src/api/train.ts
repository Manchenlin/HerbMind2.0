import request from './request'

/**
 * 练习（域2）。
 * 后端：BFF `/api/biz/train/**` → svc-training `/internal/training/**`。
 *
 * 题面接口**不返回方名**（先思后看），答案在提交后的 refText 里揭晓。
 */

/** 题库里的一道题（一道方剂一道题） */
export interface BankQuestion {
  id: string
  title: string
  /** 症象摘要 */
  symptom: string
  /** 可用题型 code */
  types: string[]
}

export interface NodeOption {
  /** book_node.id —— 章节 ref */
  id: string
  title: string
  /** 该章节的题数 */
  formulaCount: number
  practiced: boolean
  /** 本章节下的每一道题 */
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
  /** 已格式化：今天 20:14 / 昨天 / 10-09 */
  time: string
  /** 该会话得分，未评为 null */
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
  /** 选项键：A/B/C/D */
  key: string
  /** 选项文本（方名） */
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
  /** 症状描述 */
  symptoms: string
  /** 舌脉 */
  signs: string
  /** 审题提示（不含答案） */
  hint: string
  /** 题型：formula=辨方 / herb=组成 / node=归章 / book=归书 */
  questionType?: string
  /** 题干提问文本 */
  stem?: string
  /** 题面给定信息（非辨方题用） */
  given?: string
  /** 选项（已打乱） */
  options?: ChoiceOption[]
}

/** 四类选择题题型 */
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
  /** 选择题：选中选项的方名文本 */
  choice?: string
  /** 兼容原主观题 */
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
  /** rule = 确定性规则评分；agent = 语义评分；choice = 选择题 */
  scoredBy: string
  /** 选择题：是否答对 */
  correct?: boolean
  /** 选择题：正确答案方名 */
  correctAnswer?: string
  /** 选择题：结构化解析 */
  analysis?: string
}

/** 练习台选项：可练的书 / 单元 / 模式 + 最近练习 */
export function getTrainOptions() {
  return request.get<unknown, TrainOptions>('/biz/train/options')
}

/** 开练习会话并取题面。qtype 为题型 code，formulaId 给定时固定出该章节的某一道题 */
export function startSession(nodeRef: string, qtype: string, formulaId?: string) {
  return request.post<unknown, PracticeQuestion>('/biz/train/session', null, {
    params: formulaId ? { nodeRef, mode: qtype, formulaId } : { nodeRef, mode: qtype }
  })
}

/** 提交作答 → 评分 */
export function submitAnswer(payload: SubmitAnswerReq) {
  return request.post<unknown, AnswerScore>('/biz/train/answer', payload)
}

/* --------------------------- 案例盲盒（/train/blindbox） --------------------------- */

export interface Blindbox {
  caseId: string
  title: string
  /** 案例原文（截断） */
  illness: string
  /** 舌脉 */
  exam: string
  /** 开会话用的单元 ID */
  nodeId: string
  nodeTitle: string
  bookTitle: string
  /** 仅用于「我也答一遍」，页面不展示 */
  formulaId: string
  /** 已练过的盲盒次数 */
  drawnCount: number
  avgScore: number | null
}

export interface BlindboxAnswer {
  formulaName: string
  syndromeText: string
  efficacy: string
  /** 原著处方，形如「麻黄 9g」 */
  prescription: string[]
  refText: string
}

/** 抽一个盲盒（只读，不建会话） */
export function drawBlindbox() {
  return request.post<unknown, Blindbox>('/biz/train/blindbox')
}

/** 揭晓原著答案 */
export function revealBlindbox(caseId: string, formulaId?: string) {
  return request.get<unknown, BlindboxAnswer>(`/biz/train/blindbox/${caseId}/answer`, {
    params: formulaId ? { formulaId } : {}
  })
}

/* --------------------------- 背诵打卡（/train/recite） --------------------------- */

export interface ReciteItem {
  quoteId: string
  articleNo: string | null
  classicName: string
  content: string
  plainText: string | null
  /** 起句提示（前 6 字），条文号缺失时靠它定位 */
  hint: string
  /** 去标点后的字数 */
  charCount: number
  /** 今天该复习（到期或从未背过） */
  due: boolean
  /** 对 / 基本对 / 不对，没背过为 null */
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
  /** rule = 字面比对 */
  scoredBy: string
}

export function getRecite() {
  return request.get<unknown, ReciteData>('/biz/train/recite')
}

export function submitRecite(payload: { quoteId: string; text: string }) {
  return request.post<unknown, ReciteResult>('/biz/train/recite', payload)
}

/* --------------------------- 评分报告（/train/report/:id） --------------------------- */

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
  /** 累计能力画像（不是这一次答题的） */
  radar: ReportRadar[]
}

export function getReport(answerId: string) {
  return request.get<unknown, Report>(`/biz/train/report/${answerId}`)
}
