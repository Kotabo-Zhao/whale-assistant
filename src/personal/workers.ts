import { localizeWorkLine, visibleWorkerStep } from '../chat/workingStatus'

const statuses = {
  running: ['处理中', 'Working'],
  queued: ['排队中', 'Queued'],
  verifying: ['检查结果', 'Checking'],
  attention: ['等你回复', 'Needs a reply'],
  paused: ['已暂停', 'Paused'],
  blocked: ['需要处理', 'Needs attention'],
  failed: ['未完成', 'Failed'],
  completed: ['已完成', 'Done'],
  cancelled: ['已停止', 'Stopped'],
  interrupted: ['已中断', 'Interrupted'],
  unknown: ['状态待更新', 'Unavailable'],
} as const

export type WorkerStatus = keyof typeof statuses
export type WorkerGroup = 'active' | 'attention' | 'finished'
export type Worker = {
  id: string
  runId?: string
  writeSeq?: number
  title: string
  status: WorkerStatus
  group: WorkerGroup
  step: string
  question: string
  output: string
  userRequest: string
  updated: number
  canReply: boolean
  canStop: boolean
  canResume: boolean
  pending: boolean
}

export const workerLabel = (state: WorkerStatus, en: boolean) => statuses[state][en ? 1 : 0]
const text = (value: unknown) => typeof value === 'string' ? value.trim() : ''
const number = (value: unknown) => typeof value === 'number' && Number.isFinite(value) ? value : undefined
const ended = new Set(['done', 'completed', 'failed', 'cancelled', 'canceled', 'interrupted'])
const alias: Record<string, WorkerStatus> = {
  done: 'completed', starting: 'queued', canceled: 'cancelled', needs_input: 'attention', waiting: 'attention',
}

function stateOf(raw: string, question: string, stage: string): WorkerStatus {
  if (raw !== 'paused' && !ended.has(raw) && (question || stage === 'person/answer')) return 'attention'
  if (Object.hasOwn(alias, raw)) return alias[raw]
  if (Object.hasOwn(statuses, raw)) return raw as WorkerStatus
  return stage === 'person/blocked' ? 'blocked' : 'unknown'
}

export function workerFrom(value: unknown): Worker | null {
  if (!value || typeof value !== 'object') return null
  const row = value as Record<string, unknown>
  const id = text(row.id)
  if (!id) return null
  const state = text(row.state)
  const raw = ended.has(state) ? state : text(row.status) || state
  const query = text(row.attention) || text(row.question)
  const status = stateOf(raw, query, text(row.stage))
  const group = ['running', 'queued', 'verifying'].includes(status) ? 'active'
    : ['attention', 'paused', 'blocked'].includes(status) ? 'attention' : 'finished'
  const runId = text(row.runId) || undefined
  const writeSeq = number(row.writeSeq)
  const target = !!runId || writeSeq != null
  const question = group === 'attention' && status !== 'paused' ? query : ''
  const step = localizeWorkLine(visibleWorkerStep(text(row.currentStep) || text(row.progress)))
  const output = text(row.output) || text(row.livePreview) || text(row.summary)
  return {
    id, runId, writeSeq,
    title: text(row.title) || text(row.task), status, group, step, question, output, userRequest: text(row.userRequest),
    updated: number(row.updatedAtMs) || number(row.updatedAt) || number(row.finishedAtMs) || number(row.createdAt) || 0,
    canReply: target && row.canReply === true && group !== 'finished' && status !== 'verifying' && status !== 'paused',
    canStop: target && row.canStop === true && group !== 'finished' && status !== 'paused',
    canResume: !!runId && row.canResume === true && status === 'paused',
    pending: row.pending === true,
  }
}

export function workerList(raw: Record<string, unknown>): Worker[] {
  const rows = Array.isArray(raw.workers) ? raw.workers : raw.items
  if (!Array.isArray(rows)) throw new Error('Invalid worker list')
  const byId = new Map<string, Worker>()
  for (const entry of rows) {
    const row = workerFrom(entry)
    if (!row) continue
    const previous = byId.get(row.id)
    if (!previous || previous.updated < row.updated) byId.set(row.id, row)
  }
  const rank = { attention: 0, active: 1, finished: 2 }
  return Array.from(byId.values()).sort((a, b) => rank[a.group] - rank[b.group] || b.updated - a.updated)
}

export function workerHighlights(items: Worker[], now = Date.now()): Worker[] {
  return items.filter(row => row.group !== 'finished' ||
    (row.status === 'completed' && row.updated > 0 && now - row.updated < 12_000))
}

export function workerSubtitle(row: Worker, en: boolean) {
  const label = workerLabel(row.status, en)
  if (row.question) return row.question
  if (row.group === 'finished') {
    return row.output.replace(/^(?:#{1,6}|[-*+])\s+/gm, '')
      .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1').replace(/\*\*|__|`/g, '')
      .replace(/\n+/g, ' · ').trim() || label
  }
  return row.step && row.step !== label ? row.step : label
}

export function workerTime(updated: number, en: boolean, now = new Date()) {
  const date = new Date(updated)
  if (updated <= 0 || !Number.isFinite(date.getTime())) return ''
  const time = date.toLocaleTimeString(en ? 'en-US' : 'zh-CN', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
  if (date.toDateString() === now.toDateString()) return time
  const day = date.toLocaleDateString(en ? 'en-US' : 'zh-CN', {
    month: 'short', day: 'numeric', ...(date.getFullYear() !== now.getFullYear() ? { year: 'numeric' } : {}),
  })
  return day + ' ' + time
}
