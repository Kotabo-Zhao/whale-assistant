import { BellRing, ChevronRight, ListChecks, Repeat2 } from 'lucide-react'
import { t, useLanguage } from '../i18n'
import { visibleStepLabel } from '../chat/workingStatus'
import { ReminderAccess } from './ReminderAccess'
import type { RuntimeBridge, WhaleNativeChatStep } from '../platform/types'
import type { AgendaTarget } from './PlanPage'
import { agendaTarget } from './agendaTarget'

type RecordLink = { target: AgendaTarget; step: WhaleNativeChatStep }

function describe(step: WhaleNativeChatStep, task: boolean, en: boolean) {
  if (task) return t('已添加待办')
  const item = step.agenda
  if (!item || !item.localTime || !/^\d{4}-\d\d-\d\dT\d\d:\d\d$/.test(item.localTime)) {
    // Old messages contain a native label and target only. Never render a raw tool payload.
    return /^(已设提醒|已有提醒|已修改提醒)( · \d{4}-\d\d-\d\d \d\d:\d\d)?( · 请检查通知设置)?$/.test(step.label)
      ? visibleStepLabel(step.label) : t('已设提醒')
  }
  const state = item.change === 'updated' ? t('已修改提醒') : item.change === 'unchanged' ? t('已有提醒') : t('已设提醒')
  const clock = item.localTime.slice(11)
  let time = item.localTime.replace('T', ' ')
  if (item.repeat === 'daily') time = (en ? 'Daily ' : '每天 ') + clock
  if (item.repeat === 'weekly' && item.weekday && item.weekday >= 1 && item.weekday <= 7) {
    const day = en ? ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'][item.weekday - 1] : '一二三四五六日'[item.weekday - 1]
    time = (en ? 'Every ' : '每周') + day + ' ' + clock
  }
  return state + ' · ' + time
}

/** One clickable row per saved item. If the model edited an item twice, show its final state. */
export function AgendaReceipts({ steps, open, access }: {
  access?: { bridge: RuntimeBridge; notify: (permission: boolean) => void }
  steps: WhaleNativeChatStep[]
  open: (target: AgendaTarget) => void
}) {
  const en = useLanguage() === 'en'
  const links = new Map<string, RecordLink>()
  for (const step of steps) {
    const target = agendaTarget(step)
    if (target) links.set(target.kind + ':' + target.id, { step, target })
  }
  if (!links.size) return null
  const check = access && [...links.values()].some(({ step }) => step.agenda?.checkNotifications)
  return <>
    <div className="agenda-receipts" aria-label={t('操作回执')}>
      {[...links].map(([key, { step, target }]) => {
        const task = target.kind === 'tasks'
        const Icon = task ? ListChecks : target.kind === 'routines' ? Repeat2 : BellRing
        const title = typeof step.agenda?.title === 'string' ? step.agenda.title.trim().slice(0, 200) : ''
        const action = task ? (en ? 'Open to-do' : '查看待办') : t('查看提醒')
        const summary = describe(step, task, en)
        const warning = !access && step.agenda?.checkNotifications ? t('请检查通知设置') : ''
        return <button key={key} type="button" aria-label={title ? action + ' · ' + title : action}
          aria-description={[summary, warning].filter(Boolean).join(' · ')} onClick={() => open(target)}>
          <span className="tide-dot"><Icon size={18} aria-hidden="true"/></span>
          <span>
            <strong dir="auto">{title || action}</strong>
            <small>{summary}</small>
            {warning && <small className="agenda-warning">{warning}</small>}
          </span>
          <ChevronRight size={17} aria-hidden="true"/>
        </button>
      })}
    </div>
    {check && <ReminderAccess {...access}/>}
  </>
}
