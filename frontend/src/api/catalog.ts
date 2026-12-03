import request from './request'
import {
  listBooks,
  getChapters,
  getChapterUnits,
  getFormula as v3GetFormula,
  getCase as v3GetCase,
  type ChapterNode,
  type UnitItem
} from './v3'

/**
 * 目录 / 典籍适配层（2026-12-03 切到新后端 backend3_0）
 *
 * 旧后端模型：book → node(chapter/section/category) → node 下挂 formula/case/quote
 * 新后端模型：book → chapter 树 → content_unit 平铺正文（带 source 出处块 + mentions 命中方）
 *
 * 两者层级语义一致，这里做形状转换，视图层（LibraryView / NodeDetail / ShelfView 等）不用改。
 * 新后端**没有** concept of 「条文详情页」「语料导入」——这两处给出明确提示而不是静默失败。
 */

/** ===== 类型（与旧视图契约保持一致） ===== */

export interface BookTreeNode {
  id: string
  title: string
  /** chapter / section / category */
  nodeType: string
  children: BookTreeNode[]
}

export interface LinkRef {
  id: string
  name: string
}

export interface Herb {
  name: string
  dose?: number
  unit?: string
  /** 君 / 臣 / 佐 / 使 */
  role?: string
  seq?: number
}

export interface Book {
  id: string
  title: string
  bookType?: string
  bookTypeLabel?: string
  author?: string
  dynasty?: string
  edition?: string
  sourceLicense?: string
  ingestStatus?: string
  statusLabel?: string
  createdAt?: string
  unitCount?: number
  nodeCount?: number
  formulaCount?: number
  caseCount?: number
}

export interface QuoteRef {
  id: string
  articleNo?: string
  classicName?: string
  content?: string
  plainText?: string
  page?: string
  label?: string
}

export interface CaseBrief {
  id: string
  title?: string
  mainFormulaId?: string
  mainFormulaName?: string
  syndrome?: string
  page?: string
}

export interface FormulaBrief {
  id: string
  name: string
  efficacy?: string
  syndrome?: string
  page?: string
  nodeId?: string
  nodeTitle?: string
  herbs?: Herb[]
}

export interface FormulaDetail {
  id: string
  name: string
  pinyin?: string
  alias?: string
  efficacy?: string
  syndrome?: string
  sourceText?: string
  page?: string
  nodeId?: string
  nodeTitle?: string
  bookId?: string
  bookTitle?: string
  classicName?: string
  chapter?: string
  herbs: Herb[]
  quotes: QuoteRef[]
  cases: CaseBrief[]
  related: FormulaBrief[]
}

export interface CaseSection {
  id: string
  kind?: string
  content?: string
  seq: number
}

export interface CaseDetail {
  id: string
  title?: string
  unitType?: string
  mainFormulaId?: string
  mainFormulaName?: string
  syndrome?: string
  page?: string
  bookId?: string
  bookTitle?: string
  chapter?: string
  sections: CaseSection[]
  quotes: QuoteRef[]
  /** 同一主方下的其它医案（案例一/二/三 切换） */
  siblings?: CaseBrief[]
}

export interface QuoteItem {
  no?: string
  text: string
  label?: string
  formulas?: LinkRef[]
  cases?: LinkRef[]
}

export interface QuoteDetail {
  id: string
  articleNo?: string
  classicId?: string
  classicName?: string
  bookId?: string
  bookTitle?: string
  content?: string
  plainText?: string
  page?: string
  label?: string
  items: QuoteItem[]
  formulas: LinkRef[]
  cases: LinkRef[]
}

export interface NodeDetail {
  node: BookTreeNode
  bookId?: string
  bookTitle?: string
  classicId?: string
  parentId?: string
  pathText?: string
  breadcrumb: LinkRef[]
  formulas: FormulaBrief[]
  cases: CaseBrief[]
  quotes: QuoteRef[]
  childCount: number
}

export interface ImportStatus {
  importId: string
  bookId?: string
  title?: string
  status?: string
  message?: string
  createdAt?: string
}

export interface ImportRequest {
  title: string
  bookType?: string
  author?: string
  dynasty?: string
  sourceLicense?: string
  visibility?: string
  generateEmbedding?: boolean
  extractHerbs?: boolean
  note?: string
}

/** 一条知识单元的正文（原书文字原样返回，后端不做改写） */
export interface UnitText {
  id: string
  /** formula / case / node */
  refType: string
  refId: string
  title: string
  /** full / theory */
  unitType: string
  /** 原书页码，形如「第19-22页」，可能为空串 */
  page: string
  content: string
}

/** 目录节点下的全部正文，按原书页序 */
export interface NodeContent {
  nodeId: string
  nodeTitle: string
  bookId?: string
  bookTitle?: string
  units: UnitText[]
}

/* ============================== 内部工具 ============================== */

/** 新后端 level：1 章/篇、2 节、3 小节 */
function levelToNodeType(level: number): string {
  if (level <= 1) return 'chapter'
  if (level === 2) return 'section'
  return 'category'
}

function toTree(nodes: ChapterNode[]): BookTreeNode[] {
  return (nodes ?? []).map((n) => ({
    id: n.id,
    title: n.name,
    nodeType: levelToNodeType(n.level),
    children: toTree(n.children ?? [])
  }))
}

/** 单元 → 旧 UnitText（阅读页按这个渲染原文块） */
function unitToText(u: UnitItem, chapterId: string): UnitText {
  const no = u.clauseNo ? `第${u.clauseNo}条` : ''
  return {
    id: u.id,
    refType: 'node',
    refId: chapterId,
    title: no,
    unitType: 'full',
    page: '',
    content: u.displayText
  }
}

/** 取某章全部单元（后端 size 上限 40，这里翻页取全量，最多 20 页防失控） */
async function allUnits(chapterId: string): Promise<UnitItem[]> {
  const out: UnitItem[] = []
  let page = 1
  for (;;) {
    const res = await getChapterUnits(chapterId, page, 40)
    out.push(...(res.list ?? []))
    if (out.length >= (res.total ?? 0) || (res.list ?? []).length === 0 || page >= 20) break
    page += 1
  }
  return out
}

/** 「三两」「12g」这类原量直出字符串 → 旧模型的 {dose, unit}（数字优先，其余整串当单位） */
function parseDosage(text: string | null): { dose?: number; unit?: string } {
  if (!text) return {}
  const m = /^\s*([\d.]+)\s*(.*)$/.exec(text)
  if (m) {
    const n = Number(m[1])
    return { dose: Number.isFinite(n) ? n : undefined, unit: m[2] || '' }
  }
  return { unit: text }
}

/** 当前选中的书目：优先用传入/存储的 bookId，否则取已入库的第一本 */
async function resolveBookId(preferred?: string): Promise<string> {
  const books = await listBooks()
  if (!books.length) throw new Error('新后端还没有已入库的书目：请先在管理端导入一本底本')
  const hit = preferred && books.some((b) => b.bookId === preferred)
  return hit ? preferred! : books[0].bookId
}

/* ============================== 接口（域1） ============================== */

/** 书架 / 语料列表 */
export async function getBooks(): Promise<Book[]> {
  const list = await listBooks()
  return list.map((b) => ({
    id: b.bookId,
    title: b.name,
    bookType: 'classic',
    bookTypeLabel: '典籍',
    author: b.author ?? '',
    dynasty: b.dynasty ?? '',
    edition: b.edition ?? '',
    ingestStatus: '已入库',
    statusLabel: '已入库'
  }))
}

/** 典籍目录树（新后端只有 chapter 树，没有 node 下的方/案分类） */
export async function getLibraryTree(bookId?: string) {
  const id = await resolveBookId(bookId)
  const chapters = await getChapters(id)
  return toTree(chapters)
}

/** 按节点取原文正文（典籍阅读页用来还原原书版面） */
export async function getNodeContent(id: string): Promise<NodeContent> {
  const units = await allUnits(id)
  const first = units[0]
  return {
    nodeId: id,
    nodeTitle: first?.source?.chapterTitle ?? '',
    bookId: undefined,
    bookTitle: first?.source?.bookTitle ?? undefined,
    units: units.map((u) => unitToText(u, id))
  }
}

/** 目录节点详情（节点 + 正文 + 命中的方） */
export async function getNodeDetail(id: string): Promise<NodeDetail> {
  const units = await allUnits(id)
  const first = units[0]
  const chapterTitle = first?.source?.chapterTitle ?? ''
  const bookTitle = first?.source?.bookTitle ?? undefined

  // 单元里 mentions 命中的方，聚合成方剂摘要卡（旧视图右侧会列）
  const seen = new Set<string>()
  const formulas: FormulaBrief[] = []
  for (const u of units) {
    for (const m of u.mentions ?? []) {
      if (seen.has(m.formulaId)) continue
      seen.add(m.formulaId)
      formulas.push({ id: m.formulaId, name: m.name, nodeId: id, nodeTitle: chapterTitle })
    }
  }

  return {
    node: { id, title: chapterTitle, nodeType: 'chapter', children: [] },
    bookId: undefined,
    bookTitle,
    breadcrumb: [
      ...(bookTitle ? [{ id: '', name: bookTitle }] : []),
      ...(chapterTitle ? [{ id, name: chapterTitle }] : [])
    ],
    formulas,
    cases: [],
    quotes: units.map((u) => ({
      id: u.id,
      articleNo: u.clauseNo ?? undefined,
      classicName: u.source?.bookTitle ?? undefined,
      content: u.displayText,
      page: ''
    })),
    childCount: 0
  }
}

/** 方剂详情页 */
export async function getFormula(id: string): Promise<FormulaDetail> {
  const f = await v3GetFormula(id)
  return {
    id: f.formulaId,
    name: f.name,
    bookId: f.bookId,
    bookTitle: f.bookTitle,
    nodeTitle: f.bookTitle,
    classicName: f.bookTitle,
    herbs: (f.composition ?? []).map((h, i) => ({
      name: h.name,
      seq: i + 1,
      ...parseDosage(h.dosageText)
    })),
    quotes: (f.citations ?? []).map((c) => ({
      id: c.unitId,
      articleNo: c.source?.clauseNo ?? undefined,
      classicName: c.source?.bookTitle ?? f.bookTitle,
      content: c.displayText,
      plainText: c.displayText,
      page: ''
    })),
    cases: [],
    related: (f.otherBooks ?? []).map((o) => ({
      id: o.formulaId,
      name: o.name,
      nodeTitle: o.bookTitle
    }))
  }
}

/** 医案详情页 */
export async function getCase(id: string): Promise<CaseDetail> {
  const c = await v3GetCase(id)
  const main = c.formulas?.[0]
  return {
    id: c.caseId,
    title: c.source?.chapterTitle ?? '医案',
    unitType: c.sourceNature ?? undefined,
    mainFormulaId: main?.formulaId,
    mainFormulaName: main?.name,
    bookTitle: c.source?.bookTitle ?? undefined,
    chapter: c.source?.chapterTitle ?? undefined,
    sections: [{ id: `${c.caseId}-s1`, kind: '正文', content: c.displayText, seq: 1 }],
    quotes: (main?.citations ?? []).map((q) => ({
      id: q.unitId,
      articleNo: q.source?.clauseNo ?? undefined,
      classicName: q.source?.bookTitle ?? undefined,
      content: q.displayText,
      plainText: q.displayText,
      page: ''
    })),
    siblings: []
  }
}

/** 条文详情页：新后端用 content_unit 承载条文，没有独立的「条文」详情接口 */
export function getQuote(_id: string): Promise<QuoteDetail> {
  return Promise.reject(new Error('新后端没有独立的条文详情接口，请在阅读页按单元查看原文'))
}

/** 导入语料：新后端改为管理员「上传底本 + 导入任务」链路，见 api/v3 的 createImportTask */
export function importBook(_body: ImportRequest): Promise<ImportStatus> {
  return Promise.reject(
    new Error('新后端不提供语料登记接口：请用管理员端的「上传底本并导入」（POST /api/admin/import-tasks）')
  )
}

export function getImportStatus(_importId: string): Promise<ImportStatus> {
  return Promise.reject(new Error('新后端没有导入状态查询接口，导入是同步执行的'))
}
