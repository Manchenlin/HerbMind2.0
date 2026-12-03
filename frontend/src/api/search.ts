import { search as v3Search, type SearchScope } from './v3'

/**
 * 检索适配层（2026-12-03 切到新后端 backend3_0）
 *
 * 新后端只有一个统一检索 GET /app/search?q=&scope=&bookId=
 * 返回三组（units / formulas / cases）+ truncated，没有分页、没有语义检索、没有分面接口。
 *
 * 旧视图消费的是「扁平 list + facets」，这里把三组摊平成 SearchHit[]，
 * 用 refType 区分（quote / formula / case），视图的卡片渲染逻辑不用改。
 */

export interface SearchHit {
  id: string
  /** formula / case / quote */
  refType: string
  refId: string
  title?: string
  snippet?: string
  score: number
  bookId?: string
  bookTitle?: string
  classic?: string
  chapter?: string
  section?: string
  page?: string
  herbs?: string[]
  /** vector / fulltext / fuzzy / quote */
  matchedBy?: string[]
  meta?: Record<string, unknown>
}

export interface Facets {
  types: Record<string, number>
  classics: Record<string, number>
  books: Record<string, number>
}

export interface SearchResult {
  list: SearchHit[]
  total: number
  page: number
  size: number
  /** hybrid / fulltext / fuzzy / browse */
  mode?: string
  tookMs?: number
  facets: Facets
}

export interface SearchRequest {
  q: string
  type?: string
  bookId?: string
  /** 目录节点：只搜该章/节/类及其后代（书内搜索用） */
  nodeId?: string
  herb?: string
  page?: number
  size?: number
}

export interface QuoteIndexItem {
  quoteId: string
  classicName?: string
  articleNo?: string
  text: string
  page?: string
  formulas: Array<{ id: string; name: string }>
  cases: Array<{ id: string; name: string }>
}

export interface QuoteIndexResult {
  list: QuoteIndexItem[]
  total: number
  page: number
  size: number
}

/** 旧 type 参数 → 新 scope 参数 */
function toScope(type?: string): SearchScope {
  if (type === 'formula') return 'formulas'
  if (type === 'case') return 'cases'
  if (type === 'quote' || type === 'unit') return 'units'
  return 'all'
}

/** 多维 / 关键词检索 */
export async function search(q: string, opts: Omit<SearchRequest, 'q'> = {}): Promise<SearchResult> {
  const res = await v3Search(q, toScope(opts.type), opts.bookId)

  const list: SearchHit[] = []
  const types: Record<string, number> = {}

  for (const u of res.groups?.units ?? []) {
    list.push({
      id: u.unitId,
      refType: 'quote',
      refId: u.unitId,
      title: u.source?.clauseNo ? `第${u.source.clauseNo}条` : '原文',
      snippet: u.displayText,
      score: 1,
      bookTitle: u.source?.bookTitle ?? undefined,
      classic: u.source?.bookTitle ?? undefined,
      chapter: u.source?.chapterTitle ?? undefined,
      matchedBy: ['fulltext']
    })
    types.quote = (types.quote ?? 0) + 1
  }
  for (const f of res.groups?.formulas ?? []) {
    list.push({
      id: f.formulaId,
      refType: 'formula',
      refId: f.formulaId,
      title: f.name,
      snippet: f.source?.chapterTitle ?? '',
      score: 1,
      bookTitle: f.source?.bookTitle ?? undefined,
      classic: f.source?.bookTitle ?? undefined,
      chapter: f.source?.chapterTitle ?? undefined,
      matchedBy: ['fulltext']
    })
    types.formula = (types.formula ?? 0) + 1
  }
  for (const c of res.groups?.cases ?? []) {
    list.push({
      id: c.caseId,
      refType: 'case',
      refId: c.caseId,
      title: c.source?.chapterTitle ?? '医案',
      snippet: c.displayText,
      score: 1,
      bookTitle: c.source?.bookTitle ?? undefined,
      classic: c.source?.bookTitle ?? undefined,
      chapter: c.source?.chapterTitle ?? undefined,
      matchedBy: ['fulltext']
    })
    types.case = (types.case ?? 0) + 1
  }

  const classics: Record<string, number> = {}
  const books: Record<string, number> = {}
  for (const h of list) {
    if (h.classic) classics[h.classic] = (classics[h.classic] ?? 0) + 1
    if (h.bookTitle) books[h.bookTitle] = (books[h.bookTitle] ?? 0) + 1
  }

  return {
    list,
    total: list.length,
    page: 1,
    size: list.length,
    mode: 'fulltext',
    facets: { types, classics, books }
  }
}

/** 语义检索：新后端未提供，退化为统一检索（结果等价，只是没有向量召回） */
export function semanticSearch(body: SearchRequest) {
  return search(body.q, body)
}

/** 条文反向索引：用 units 组承载 */
export async function getQuoteIndex(
  q: string,
  page = 1,
  size = 20,
  bookId?: string
): Promise<QuoteIndexResult> {
  const res = await v3Search(q, 'units', bookId)
  const all = (res.groups?.units ?? []).map((u) => ({
    quoteId: u.unitId,
    classicName: u.source?.bookTitle ?? undefined,
    articleNo: u.source?.clauseNo ?? undefined,
    text: u.displayText,
    page: '',
    formulas: [],
    cases: []
  }))
  return { list: all.slice((page - 1) * size, page * size), total: all.length, page, size }
}

/** 分面统计：由检索结果实时聚合（新后端没有独立分面接口） */
export async function getFacets(q = '', bookId?: string): Promise<Facets> {
  if (!q) return { types: {}, classics: {}, books: {} }
  const r = await search(q, { bookId })
  return r.facets
}
