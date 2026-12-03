import { getBooks, type Book, type FormulaDetail } from './catalog'
import type { SearchHit } from './search'
import { getStats, listBooks, reviewsSummary } from './v3'

/**
 * 首页适配层（2026-12-03 切到新后端 backend3_0）
 *
 * 旧后端有 /api/biz/home 聚合接口（统计 + 今日方 + 图谱预览 + 热词）；
 * 新后端没有聚合层，这里就地拼：书单与连续天数是真实数据，
 * 图谱 / 今日方 / 热词新后端不提供 → 放在 degraded 里，首页据此隐藏对应模块。
 */

export interface GraphNode {
  id: string
  type: string
  name: string
  level: number
}

export interface GraphEdge {
  source: string
  target: string
  rel: string
}

export interface GraphPreview {
  nodes: GraphNode[]
  edges: GraphEdge[]
  formulaId?: string
}

export interface Home {
  stats?: {
    books: number
    nodes: number
    formulas: number
    cases: number
    quotes: number
    vectors: number
  }
  books?: Book[]
  today?: FormulaDetail
  graph?: GraphPreview
  graphSource?: string
  hotKeywords?: string[]
  hotHits?: SearchHit[]
  degraded?: string[]
}

/** 首页聚合（本地拼装） */
export async function getHome(): Promise<Home> {
  const [books, raw, st] = await Promise.all([
    getBooks().catch(() => []),
    listBooks().catch(() => []),
    getStats().catch(() => null)
  ])
  await reviewsSummary().catch(() => null)

  return {
    stats: {
      books: st?.books ?? raw.length,
      nodes: st?.chapters ?? 0,
      formulas: st?.formulas ?? 0,
      cases: st?.cases ?? 0,
      quotes: st?.units ?? 0,
      vectors: st?.compositions ?? 0
    },
    books,
    today: undefined,
    graph: undefined,
    graphSource: undefined,
    hotKeywords: [],
    hotHits: [],
    degraded: ['graph', 'today', 'hotKeywords']
  }
}
