/**
 * 首页不再有自己的聚合接口（2026-12-04 定案）。
 *
 * 首页只做既有资源的只读编排：GET /api/app/progress、/reviews/summary、/stats，
 * 因此原先在这里本地拼装的 getHome() 已删除；只留下图谱预览的类型，
 * 供仍在使用旧结构的 FormulaView / MiniGraph 引用。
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
