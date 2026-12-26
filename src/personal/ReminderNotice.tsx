import { BellRing, ChevronRight, ListChecks, Repeat2 } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { AgendaTarget } from './PlanPage'

const reference = /^(reminder|recurring|todo-reminder):([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}):(\d{10,13})$/

export function ReminderNotice({ id, itemKey, text, open }: {
  id: string
  itemKey: string
  text: string
  open: (target?: AgendaTarget) => void
}) {
  const en = useLanguage() === 'en'
  const parts = reference.exec(itemKey)
  const recurring = parts?.[1] === 'recurring'
  const time = parts && new Date(Number(parts[3]))
  const task = parts?.[1] === 'todo-reminder'
  const Icon = task ? ListChecks : recurring ? Repeat2 : BellRing
  const title = task ? (en ? 'To-do reminder' : '待办提醒')
    : recurring ? (en ? 'Recurring reminder' : '重复提醒') : (en ? 'Reminder' : '提醒')
  const target: AgendaTarget | undefined = parts ? {
    kind: task ? 'tasks' : recurring ? 'routines' : 'reminders', id: parts[2],
  } : undefined
  return <article tabIndex={-1} id={'chat-' + id} className="whale-msg whale-msg-assistant reminder-notice">
    <button type="button" onClick={() => open(target)}>
      <span className="tide-dot"><Icon size={19}/></span>
      <span>
        <small>{title}
          {time && <time dateTime={time.toISOString()}>{time.toLocaleString(en ? 'en-US' : 'zh-CN', {
            month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
          })}</time>}
        </small>
        <strong dir="auto">{text}</strong>
      </span>
      <ChevronRight size={17} aria-hidden="true"/>
    </button>
  </article>
}
