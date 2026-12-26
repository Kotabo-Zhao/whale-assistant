import { useEffect, useState } from 'react'
import { ArrowUpRight, BookOpen } from 'lucide-react'
import type { RuntimeBridge } from '../platform/types'
import { useLanguage } from '../i18n'
import { dayStart, type DayBook, type DayEntry } from './daybook'

type Lead = { row: DayEntry; label: string; count: number }

function requestedText(row: DayEntry, now: number, en: boolean) {
  const date = row.at ? new Date(row.at) : undefined
  const when = row.at >= dayStart(now) && row.at < dayStart(now, 1) ? (en ? 'today' : '今天')
    : row.at >= dayStart(now, 1) && row.at < dayStart(now, 2) ? (en ? 'tomorrow' : '明天')
      : date?.toLocaleDateString(en ? 'en-US' : 'zh-CN', { month: 'short', day: 'numeric' }) ?? ''
  const quoted = row.title.replace(/[\r\n]+/g, ' ').replace(/[「」]/g, ' ')
  if (en) return `Help me prepare for “${quoted}”${when ? ' ' + when : ''}. Use my notes and preferences to summarize the key facts and open questions. Keep my schedule unchanged.`
  return `帮我准备${when ? when + '的' : ''}「${quoted}」。结合已有资料和我的习惯，按原文整理要点和待确认的问题，不要修改安排。`
}

/** Read one local suggestion. Only a deliberate tap starts a model request. */
export function Preparation({ book, bridge, now, focus, prepare, locked }: {
  book: DayBook; bridge: RuntimeBridge; now: number; focus?: DayEntry
  prepare: (text: string) => void; locked: boolean
}) {
  const en = useLanguage() === 'en'
  const [lead, set] = useState<Lead>()
  useEffect(() => {
    let ticket = 0
    const load = () => {
      const current = ++ticket
      if (document.hidden || !book.entries.some(row => ['tasks', 'reminders', 'routines'].includes(row.kind) &&
        (row.state === 'scheduled' || row.state === 'open'))) {
        set(undefined)
        return
      }
      void bridge.companionDashboard({ operation: 'personalPreparation' }).then(data => {
        if (ticket !== current) return
        const row = book.entries.find(item => item.id === data.id && item.kind === data.kind &&
          item.title === data.title && item.at === data.at && (item.state === 'open' || item.state === 'scheduled'))
        if (!row || typeof data.label !== 'string' ||
          typeof data.count !== 'number' || !Number.isInteger(data.count) || data.count < 1 || data.count > 3) {
          set(undefined)
          return
        }
        set({ row, label: data.label.slice(0, 42), count: data.count })
      }).catch(() => { if (ticket === current) set(undefined) })
    }
    load()
    document.addEventListener('visibilitychange', load)
    return () => { ticket++; document.removeEventListener('visibilitychange', load) }
  }, [book, bridge])
  if (!lead || !book.entries.includes(lead.row)) return null
  const { row, count, label } = lead
  const same = focus?.id === row.id && focus.kind === row.kind
  const subject = same ? (en ? 'Related notes' : '相关资料') : row.title
  return <button type="button" className="daily-prepare" disabled={locked} onClick={() => prepare(requestedText(row, now, en))}>
    <BookOpen size={17} aria-hidden="true"/>
    <span>
      <strong dir="auto">{subject}</strong>
      <small dir="auto">{label
        ? label + (count === 1 ? '' : en ? ` +${count - 1} more` : ` 等 ${count} 份`)
        : en ? `${count} related ${count === 1 ? 'note' : 'notes'}` : `找到 ${count} 份相关资料`}</small>
    </span>
    <b>{en ? 'Prepare' : '整理要点'}<ArrowUpRight size={14} aria-hidden="true"/></b>
  </button>
}
