import type { QuickPanel } from './quickAction'

/** The start page only reads projections. Mutations always go to the owning store. */
export type EntryKind = 'reminders' | 'routines' | 'tasks' | 'errands' | 'updates'
export type DayEntry = {
  id: string
  kind: EntryKind
  state: string
  title: string
  at: number
  rank: number
  hint?: string
  note?: string
  session?: string
  review?: string
  revision?: string
  weekday?: number
  hour?: number
  minute?: number
}

export type DayBook = {
  entries: DayEntry[]
  issues: string[]
  moreTasks: boolean
  notifications: string
  quietStart?: number
  quietEnd?: number
}

export type ChatRequest = { session?: string; draft?: string; submit?: string; voice?: boolean; focus?: boolean; errand?: string; panel?: QuickPanel }

export const sessionKey = 'whale.nativeChatSessions.v2'
export const activeSessionKey = 'whale.nativeChatActiveSession.v2'

function record(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

function integer(value: unknown) {
  return typeof value === 'number' && Number.isSafeInteger(value) ? value : undefined
}

export function recentSessions(): { id: string; title: string; at: number }[] {
  try {
    const rows: unknown = JSON.parse(localStorage.getItem(sessionKey) ?? '[]')
    if (!Array.isArray(rows)) return []
    return rows.flatMap((item: unknown) => {
      if (!record(item) || typeof item.id !== 'string' || !/^[A-Za-z0-9_.-]{1,200}$/.test(item.id)) return []
      return [{ id: item.id, title: typeof item.title === 'string' && Array.isArray(item.messages) && item.messages.length ? item.title.slice(0, 52) : '', at: stamp(item.updatedAt) }]
    }).sort((a, b) => b.at - a.at).slice(0, 24)
  } catch { return [] }
}

const stamp = (value: unknown) => typeof value === 'number' && Number.isSafeInteger(value) && value > 0 && value < 8.64e15 ? value : 0
const kinds: EntryKind[] = ['reminders', 'routines', 'tasks', 'errands', 'updates']
const optional = (value: unknown) => typeof value === 'string' && value ? value : undefined

export function parseDayBook(snapshot: Record<string, unknown>): DayBook {
  const issues = new Set(Array.isArray(snapshot.issues) ? snapshot.issues.filter(v => typeof v === 'string') : [])
  const entries: DayEntry[] = []
  const seen = new Set<string>()
  for (const kind of kinds) {
    const items = snapshot[kind]
    if (!Array.isArray(items)) { issues.add(kind); continue }
    for (const item of items as unknown[]) {
      if (!record(item) || typeof item.id !== 'string' || !item.id.trim() ||
          typeof item.title !== 'string' || !item.title.trim()) {
        issues.add(kind)
        continue
      }
      const key = kind + '/' + item.id
      if (seen.has(key)) continue
      seen.add(key)
      const state = optional(item.state) ?? 'open'
      if (['done', 'cancelled', 'archived'].includes(state)) continue
      entries.push({
        kind, state, id: item.id, title: item.title.trim(), at: stamp(item.at),
        note: kind === 'tasks' ? optional(item.note)?.slice(0, 400) : undefined,
        hint: optional(item.hint), session: optional(item.session),
        review: optional(item.review), revision: optional(item.revision),
        rank: integer(item.rank) ?? Number.MAX_SAFE_INTEGER,
        weekday: integer(item.weekday), hour: integer(item.hour), minute: integer(item.minute),
      })
    }
  }
  return {
    entries, issues: Array.from(issues), moreTasks: snapshot.moreTasks === true,
    notifications: optional(snapshot.notifications) ?? 'UNAVAILABLE',
    quietStart: integer(snapshot.quietStart), quietEnd: integer(snapshot.quietEnd),
  }
}

export const dayStart = (now: number, add = 0) => {
  const date = new Date(now)
  date.setDate(date.getDate() + add)
  date.setHours(0, 0, 0, 0)
  return date.getTime()
}

export const resolved = (item: DayEntry) => item.state === 'delivered' || item.state === 'missed'
export const needsDecision = (item: DayEntry) => ['approval', 'question', 'uncertain', 'conflict', 'failed', 'paused', 'candidate'].includes(item.state)

export function priority(item: DayEntry, now: number): number {
  if (resolved(item)) return 8
  if (['approval', 'question', 'uncertain'].includes(item.state)) return 0
  if (['conflict', 'failed'].includes(item.state)) return 1
  if (item.at && item.kind !== 'updates' && item.at < now + 3600000) return 2
  if (item.state === 'result') return 3
  if (item.at && item.kind !== 'updates' && item.at < dayStart(now, 1)) return 4
  if (needsDecision(item)) return 5
  if (item.kind === 'updates') return 7
  return 6
}

export function organize(book: DayBook, now: number) {
  const sorted = [...book.entries].sort((a, b) => priority(a, now) - priority(b, now) ||
    (a.kind === 'updates' && b.kind === 'updates' ? b.at - a.at : (a.at || Infinity) - (b.at || Infinity)) || a.rank - b.rank)
  const pending = sorted.filter(row => !resolved(row) && row.kind !== 'updates')
  const today = pending.filter(r => r.at >= dayStart(now) && r.at < dayStart(now, 1))
  const decisions = pending.filter(needsDecision)
  const all = sorted.filter(r => !resolved(r))
  const next = pending.filter(r => r.at >= now).sort((a, b) => a.at - b.at)[0]
  return { sorted, pending, today, decisions, all, next }
}

export function localInput(at: number) {
  const date = new Date(at)
  return [date.getFullYear(), '-', two(date.getMonth() + 1), '-', two(date.getDate()), 'T', two(date.getHours()), ':', two(date.getMinutes())].join('')
}
export const two = (n: number) => String(n).padStart(2, '0')
export function timeOfDay(minute: number) {
  return [Math.floor(minute / 60), minute % 60].map(value => String(value).padStart(2, '0')).join(':')
}

export const clockText = (at: number) => {
  const date = new Date(at)
  return two(date.getHours()) + ':' + two(date.getMinutes())
}

export function relativeTime(at: number, now: number, en: boolean, withToday = false) {
  if (!at) return ''
  const clock = clockText(at)
  if (dayStart(at) === dayStart(now)) return (withToday ? (en ? 'Today ' : '今天 ') : '') + clock
  if (dayStart(at) === dayStart(now, 1)) return (en ? 'Tomorrow ' : '明天 ') + clock
  if (dayStart(at) === dayStart(now, -1)) return (en ? 'Yesterday ' : '昨天 ') + clock
  const day = new Date(at)
  const year = day.getFullYear() === new Date(now).getFullYear() ? '' : day.getFullYear() + '/'
  return year + (day.getMonth() + 1) + '/' + day.getDate() + ' ' + clock
}

export function nextHour(now: number, hour: number, addDays = 0) {
  const date = new Date(dayStart(now, addDays))
  date.setHours(hour)
  if (date.getTime() <= now + 10000) date.setDate(date.getDate() + 1)
  return date.getTime()
}

export function createReminder(text: string, value: string, repeat: 'once' | 'daily' | 'weekly', now: number, originalTime?: number) {
  const date = new Date(value)
  const title = text.trim()
  if (!title || title.length > 200 || !Number.isFinite(date.getTime()) || localInput(date.getTime()) !== value) return null
  if (repeat !== 'once') return {
    operation: 'recurringAdd', text: title, hour: date.getHours(), minute: date.getMinutes(),
    weekday: repeat === 'daily' ? 0 : date.getDay() || 7,
  }
  // A minute-precision picker must not turn "in a minute" into two seconds at 12:34:58.
  // Keep seconds only while the selection still represents the same local minute.
  const at = originalTime !== undefined && Number.isSafeInteger(originalTime) && localInput(originalTime) === value
    ? originalTime : date.getTime()
  return at <= now + 10000 ? null : { operation: 'reminderAdd', text: title, at }
}

export function greeting(hour: number, en: boolean) {
  if (hour < 5) return en ? 'Still up?' : '夜深了'
  if (hour < 11) return en ? 'Good morning' : '早上好'
  if (hour < 14) return en ? 'Good afternoon' : '中午好'
  if (hour < 18) return en ? 'Good afternoon' : '下午好'
  return en ? 'Good evening' : '晚上好'
}

export function entryLabel(row: DayEntry, now: number, en: boolean) {
  if (row.kind === 'updates') return en ? 'From Whale' : '小鲸的近况'
  if (row.state === 'failed') return en ? 'Needs attention' : '未能完成'
  if (row.state === 'missed') return en ? 'Missed' : '已错过'
  if (row.state === 'delivered') return en ? 'Notified' : '已提醒'
  if (row.kind === 'routines') return row.weekday ? (en ? 'Weekly' : '每周') : (en ? 'Daily' : '每天')
  if (row.kind === 'reminders') return row.at < now ? (en ? 'Due' : '已到时间') : (en ? 'Reminder' : '提醒')
  if (row.kind === 'tasks') return row.state === 'candidate' ? (en ? 'Add to plan?' : '要加入待办吗') : (en ? 'To do' : '待办')
  const captions: Record<string, [string, string]> = {
    approval: ['等你确认', 'Needs approval'], question: ['等你决定', 'Needs a decision'],
    uncertain: ['结果待核实', 'Check outcome'], conflict: ['时间冲突', 'Time conflict'],
    result: ['有新进展', 'New result'], waiting: ['等待条件', 'Waiting'],
    paused: ['可以继续', 'Paused'], running: ['正在办理', 'In progress'],
    ready: ['资料已备好', 'Ready to review'], open: ['跟进中', 'Following up'],
  }
  return (captions[row.state] ?? captions.open)[en ? 1 : 0]
}
