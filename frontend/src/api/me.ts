import type { UserDto } from './user'
import {
  appMe,
  listFavorites,
  addFavorite as v3AddFavorite,
  removeFavorite as v3RemoveFavorite,
  listNotes,
  addNote as v3AddNote,
  deleteNote as v3DeleteNote,
  wrongAnswers,
  reviewsSummary
} from './v3'

/**
 * 「我的」适配层（2026-12-03 切到新后端 backend3_0）
 *
 * 旧后端有专门的聚合接口（dashboard / profile / collection / path），
 * 新后端只提供原子能力：收藏、笔记、错题本、复习概览。
 *
 * 因此：能用真实数据的（收藏、笔记、错题、连续天数）照实映射；
 * 新后端没有的（掌握度雷达、方证库、学习路径）返回「空态」形状，
 * 让视图渲染空状态而不是弹错误。
 */

export interface MeStats {
  totalMinutes: number
  streakDays: number
  mastery: number
  litNodes: number
  answerCount: number
}

export interface RadarItem {
  key: string
  label: string
  value: number
}

export interface MeShortcuts {
  favorites: number
  notes: number
  wrong: number
}

export interface TimelineItem {
  time: string
  text: string
  eventType: string
}

export interface MeDashboard {
  user: UserDto | null
  stats: MeStats
  radar: RadarItem[]
  shortcuts: MeShortcuts
  timeline: TimelineItem[]
}

/** 拉取总览：用户 + 复习概览 + 三类计数 */
export async function getMeDashboard(): Promise<MeDashboard> {
  const [user, summary, favs, notes, wrong] = await Promise.all([
    appMe().catch(() => null),
    reviewsSummary().catch(() => ({ dueCount: 0, streakDays: 0 })),
    listFavorites().catch(() => []),
    listNotes().catch(() => []),
    wrongAnswers(1).catch(() => ({ list: [], total: 0, page: 1, size: 20 }))
  ])

  return {
    user: user
      ? { id: user.userId, username: user.account, role: user.role, nickname: user.account, avatar: '' }
      : null,
    stats: {
      totalMinutes: 0,
      streakDays: summary.streakDays ?? 0,
      mastery: 0,
      litNodes: 0,
      answerCount: wrong.total ?? 0
    },
    radar: [],
    shortcuts: { favorites: favs.length, notes: notes.length, wrong: wrong.total ?? 0 },
    timeline: []
  }
}

/* ------------------------- 学习档案（/me/profile） ------------------------- */

export interface ClassicItem {
  key: string
  title: string
  mastery: number
  practiced: number
  total: number
  answers: number
  status: string
}

export interface PathItem {
  step: number
  nodeId: string
  title: string
  bookTitle: string
  formulaCount: number
  reason: string
}

export interface ProfileSummary {
  answers: number
  litNodes: number
  streakDays: number
  minutes: number
  mastery: number
}

export interface MeProfile {
  radar: RadarItem[]
  classics: ClassicItem[]
  path: PathItem[]
  weakPoints: string[]
  summary: ProfileSummary
}

/**
 * 学习档案：新后端没有按经典拆解的统计接口，只保留连续天数，其余空态。
 */
export async function getMeProfile(): Promise<MeProfile> {
  const summary = await reviewsSummary().catch(() => ({ dueCount: 0, streakDays: 0 }))
  return {
    radar: [],
    classics: [],
    path: [],
    weakPoints: [],
    summary: {
      answers: 0,
      litNodes: 0,
      streakDays: summary.streakDays ?? 0,
      minutes: 0,
      mastery: 0
    }
  }
}

/* ------------------------- 收藏夹（/me/favorites） ------------------------- */

export interface FavoriteItem {
  id: string
  targetType: string
  targetLabel: string
  targetId: string
  title: string
  subtitle: string
  link: string
  createdLabel: string
}

export interface FavoriteList {
  items: FavoriteItem[]
  total: number
}

/** 新后端 targetType：content_unit / formula / case_record */
function labelOfTarget(t: string): string {
  if (t === 'formula') return '方剂'
  if (t === 'case_record') return '医案'
  if (t === 'content_unit') return '原文'
  return t
}

function linkOfTarget(t: string, id: string): string {
  if (t === 'formula') return `/formula/${id}`
  if (t === 'case_record') return `/case/${id}`
  return `/node/${id}`
}

function dayLabel(iso?: string | null): string {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  if (d.toDateString() === new Date().toDateString()) return '今天'
  const mm = String(d.getMonth() + 1).padStart(2, '0')
  const dd = String(d.getDate()).padStart(2, '0')
  return `${mm}-${dd}`
}

export async function getFavorites(): Promise<FavoriteList> {
  const list = await listFavorites()
  const items = (list ?? []).map((f) => ({
    id: f.id,
    targetType: f.targetType,
    targetLabel: labelOfTarget(f.targetType),
    targetId: f.targetId,
    title: f.targetId,
    subtitle: '',
    link: linkOfTarget(f.targetType, f.targetId),
    createdLabel: dayLabel(f.createdAt)
  }))
  return { items, total: items.length }
}

export async function addFavorite(targetType: string, targetId: string): Promise<FavoriteList> {
  await v3AddFavorite(targetType, targetId)
  return getFavorites()
}

export async function removeFavorite(id: string): Promise<FavoriteList> {
  await v3RemoveFavorite(id)
  return getFavorites()
}

/* -------------------------- 我的笔记（/me/notes） -------------------------- */

export interface NoteItem {
  id: string
  targetType: string
  targetLabel: string
  targetId: string
  targetTitle: string
  content: string
  link: string
  createdLabel: string
}

export interface NoteList {
  items: NoteItem[]
  total: number
}

export async function getNotes(): Promise<NoteList> {
  const list = await listNotes()
  const items = (list ?? []).map((n) => ({
    id: n.id,
    targetType: n.targetType,
    targetLabel: labelOfTarget(n.targetType),
    targetId: n.targetId,
    targetTitle: n.targetId,
    content: n.text,
    link: linkOfTarget(n.targetType, n.targetId),
    createdLabel: dayLabel(n.createdAt)
  }))
  return { items, total: items.length }
}

export async function saveNote(payload: {
  targetType: string
  targetId: string
  content: string
}): Promise<NoteList> {
  await v3AddNote({ targetType: payload.targetType, targetId: payload.targetId, text: payload.content })
  return getNotes()
}

export async function removeNote(id: string): Promise<NoteList> {
  await v3DeleteNote(id)
  return getNotes()
}

/* --------------------------- 错题本（/me/wrong） --------------------------- */

export interface WrongItem {
  unitRef: string
  nodeTitle: string
  bookTitle: string
  lastScore: number
  bestScore: number | null
  attempts: number
  addedLabel: string
}

export interface WrongBook {
  items: WrongItem[]
  summary: { total: number; cleared: number }
}

export async function getWrongBook(): Promise<WrongBook> {
  const page = await wrongAnswers(1)
  const items = (page.list ?? []).map((w) => ({
    unitRef: w.unitId ?? w.questionId,
    nodeTitle: w.stem,
    bookTitle: w.source?.bookTitle ?? '—',
    lastScore: 0,
    bestScore: null,
    attempts: w.wrongCount ?? 0,
    addedLabel: dayLabel(w.lastWrongAt)
  }))
  return { items, summary: { total: page.total ?? items.length, cleared: 0 } }
}

/** 新后端错题本没有「移除单条」接口，只能随学习记录整本清空 */
export function removeWrong(_unitRef: string): Promise<WrongBook> {
  return Promise.reject(new Error('新后端不支持单条移出错题本'))
}

/* ------------------------ 我的方证库（/me/collection） ------------------------ */

export interface FormulaLibItem {
  formulaId: string
  name: string
  nodeTitle: string
  bookTitle: string
  practices: number
  bestScore: number
  lastScore: number
  lastLabel: string
  status: string
}

export interface FormulaLib {
  items: FormulaLibItem[]
  summary: { total: number; mastered: number; learning: number; weak: number }
}

/** 新后端没有方证库统计，返回空态 */
export async function getCollection(): Promise<FormulaLib> {
  return { items: [], summary: { total: 0, mastered: 0, learning: 0, weak: 0 } }
}

/* --------------------------- 学习路径（/me/path） --------------------------- */

export interface PathStep {
  seq: number
  nodeId: string
  title: string
  bookTitle: string
  formulaCount: number
  score: number | null
  reason: string
  state: string
}

export interface PathPlan {
  practiced: number
  total: number
  percent: number
  done: PathStep[]
  todo: PathStep[]
}

/** 新后端没有学习路径编排，返回空态 */
export async function getPath(): Promise<PathPlan> {
  return { practiced: 0, total: 0, percent: 0, done: [], todo: [] }
}
