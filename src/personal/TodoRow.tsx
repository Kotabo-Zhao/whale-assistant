import { Bell, Check, CheckCircle2, Circle, Ellipsis, FileText, Plus, RotateCcw } from 'lucide-react'
import { relativeTime } from './daybook'
import { activeTime, todoLabel, todoSource, type Todo } from './useTodos'

export function TodoRow({ row, en, busy, toggle, schedule, more, ask }: {
  row: Todo; en: boolean; busy: boolean; toggle: () => void; schedule: () => void; more: () => void; ask: () => void
}) {
  const candidate = row.state === 'candidate'
  const open = row.state === 'open'
  const at = activeTime(row)
  const title = open ? (en ? 'Mark done' : '完成') : candidate ? (en ? 'Add to list' : '标记待处理') : (en ? 'Reopen' : '恢复待办')
  const Mark = open ? Circle : candidate ? Plus : row.state === 'done' ? CheckCircle2 : RotateCcw
  const linked = todoSource(row)
  const meta = [
    open ? '' : todoLabel(row.state, en),
    row.sourceKind === 'shared_material' ? (en ? 'From library' : '资料整理')
      : row.sourceKind === 'notification' ? (en ? 'From a notification' : '通知整理') : '',
    linked ? (en ? 'Linked' : '已关联资料') : '',
    at ? relativeTime(at, Date.now(), en, true) : '',
    row.reminderStatus === 2 && open ? (en ? 'Check reminder' : '请核对提醒') : '',
  ].filter(Boolean).join(' · ')
  return <article className="todo-row" data-state={row.state} aria-label={row.text}>
    <button type="button" className="todo-mark" aria-label={title} disabled={busy} onClick={toggle}>
      <Mark size={22} strokeWidth={1.75} aria-hidden="true"/>
    </button>
    <button type="button" className="todo-title" disabled={busy} onClick={more}>
      <strong dir="auto">{row.text}</strong>
      {meta && <small>{meta}</small>}
    </button>
    {linked && <button type="button" aria-label={en ? 'Ask about linked material' : '用关联资料提问'} disabled={busy} onClick={ask}>
      <FileText size={17}/>
    </button>}
    {(open || candidate) && <button type="button" className={at ? 'has-date' : ''} disabled={busy} onClick={schedule}
      aria-label={at ? (en ? 'Change reminder' : '修改提醒') : (en ? 'Set reminder' : '安排提醒')}><Bell size={17}/></button>}
    <button type="button" aria-label={en ? 'More options' : '更多操作'} disabled={busy} onClick={more}><Ellipsis size={19}/></button>
  </article>
}

export function TodoEvidence({ row, en }: { row: Todo; en: boolean }) {
  if (row.sourceKind === 'conversation') {
    const note = typeof row.note === 'string' ? row.note.trim().slice(0, 400) : ''
    return note && note !== row.text ? <p dir="auto" className="tide-task-note">{note}</p> : null
  }
  const assessment = row.assessment && typeof row.assessment === 'object' ? row.assessment as Record<string, unknown> : null
  const source = typeof row.sourcePreview === 'string' ? row.sourcePreview : ''
  if (!assessment && !source) return null
  return <div className="todo-evidence">
    {assessment && <>
      <span><Check size={16}/>{assessment.owner === 'user'
        ? (en ? 'Suggested for you. Check the source.' : '模型判断与你有关，请核对依据')
        : (en ? 'The owner is unclear.' : '责任人尚未核实')}</span>
      {typeof assessment.action === 'string' && <p>{assessment.action}</p>}
      {typeof assessment.evidence_quote === 'string' && <blockquote>{assessment.evidence_quote}</blockquote>}
      {typeof assessment.reason === 'string' && <details><summary>{en ? 'Why this was suggested' : '为什么识别为待办'}</summary><p>{assessment.reason}</p></details>}
    </>}
    {source && <div><strong>{en ? 'Source' : '识别依据'}</strong><p dir="auto">{source}</p></div>}
  </div>
}
