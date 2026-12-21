import { useState, type FormEvent } from 'react'
import { Bell, Check, ChevronRight, CircleAlert, Clock, NotebookPen, Repeat2, ShieldCheck, Trash2 } from 'lucide-react'
import { useLanguage } from '../i18n'
import { createReminder, entryLabel, localInput, nextHour, relativeTime, type DayEntry } from './daybook'

type Request = Record<string, unknown>
export type Persist = (request: Request, receipt: string) => Promise<void>
type Repeat = 'once' | 'daily' | 'weekly'

export function ReminderForm({ submit, status, busy, initial, notify, defaultTitle = '', defaultTime, defaultRepeat = 'once' }: {
  submit: Persist; status?: string; busy: boolean; initial?: DayEntry; notify: () => void
  defaultTitle?: string; defaultTime?: number; defaultRepeat?: Repeat
}) {
  const en = useLanguage() === 'en'
  const [text, setText] = useState(initial?.title ?? defaultTitle)
  const [now] = useState(Date.now)
  const firstTime = initial?.at && initial.at > now ? initial.at : defaultTime ?? now + 1800000
  const [originalTime, setOriginalTime] = useState<number | undefined>(firstTime)
  const [at, setAt] = useState(() => localInput(firstTime))
  const [repeat, setRepeat] = useState<Repeat>(initial?.kind === 'routines' ? (initial.weekday ? 'weekly' : 'daily') : defaultRepeat)
  const [invalid, setInvalid] = useState(false)
  const update = (next: string, exact?: number) => { setAt(next); setOriginalTime(exact); setInvalid(false) }
  const presets: [string, () => number][] = [
    [en ? 'In 15 min' : '15 分钟后', () => Date.now() + 900000],
    [en ? 'In an hour' : '1 小时后', () => Date.now() + 3600000],
    [en ? 'Tomorrow 9 am' : '明早 9 点', () => nextHour(Date.now(), 9, 1)],
  ]
  const showTime = repeat === 'once'
  const request = (event: FormEvent) => {
    event.preventDefault()
    const plan = createReminder(text, at, repeat, Date.now(), originalTime)
    if (!plan) { setInvalid(true); return }
    let data: Request = plan
    if (initial && initial.kind === 'tasks') {
      data = { operation: 'taskUpdate', id: initial.id, expectedState: initial.state, expectedRevision: initial.revision, reminderAtMs: plan.at }
    } else if (initial) {
      data = { ...plan, operation: initial.kind === 'routines' ? 'recurringEdit' : 'reminderMove', id: initial.id, expected: initial.review }
    }
    const when = showTime ? relativeTime(new Date(at).getTime(), Date.now(), en, true)
      : (repeat === 'daily' ? (en ? 'Daily' : '每天') : (en ? 'Weekly' : '每周')) + ' ' + at.slice(-5)
    void submit(data, (en ? 'Saved · ' : '已记下 · ') + when + (status === 'READY' ? '' : (en ? ' · Check notifications' : ' · 请检查通知权限')))
  }
  const schedule = (repeat: Repeat) => repeat === 'once' ? (en ? 'Once' : '单次') : repeat === 'daily' ? (en ? 'Daily' : '每天') : (en ? 'Weekly' : '每周')
  const options: Repeat[] = initial ? (initial.kind === 'routines' ? ['daily', 'weekly'] : ['once']) : ['once', 'daily', 'weekly']
  return <form onSubmit={request} className="tide-form tide-reminder-form">
    <label>{en ? 'Remind me about' : '提醒我做什么'}<input type="text" required maxLength={200} data-focus={initial || defaultTitle.trim() ? undefined : true} value={text}
      onChange={e => setText(e.target.value)} placeholder={en ? 'Pick up my parcel' : '比如，下楼取快递'} readOnly={initial?.kind === 'tasks'}/></label>
    {options.length > 1 && <div className="tide-segments">{options.map(value =>
      <button type="button" key={value} aria-pressed={repeat === value} onClick={() => { setRepeat(value); setInvalid(false) }}>{schedule(value)}</button>)}</div>}
    {showTime ? <>
      <label>{en ? 'Date and time' : '哪天、几点'}<input type="datetime-local" required value={at} onChange={e => update(e.target.value)}/></label>
      <div className="tide-chips">{presets.map(([label, resolveTime]) => <button type="button" key={label} onClick={() => {
        const time = resolveTime()
        update(localInput(time), time)
      }}>{label}</button>)}</div>
    </> : <div className="tide-form-row">
      {repeat === 'weekly' && <label>{en ? 'Day' : '星期'}<select value={new Date(at).getDay()} onChange={event => {
        const date = new Date(at)
        date.setDate(date.getDate() + Number(event.target.value) - date.getDay())
        update(localInput(date.getTime()))
      }}>{(en ? ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'] : ['周日', '周一', '周二', '周三', '周四', '周五', '周六']).map((day, index) =>
        <option value={index} key={index}>{day}</option>)}</select></label>}
      <label>{en ? 'Time' : '提醒时间'}<input type="time" required value={at.slice(11)} onChange={e => update(at.slice(0, 11) + e.target.value)}/></label>
    </div>}
    {invalid && <p role="alert">{en ? 'Enter a title and choose a valid future time.' : '请填好内容，选择一个有效的未来时间。'}</p>}
    {status === 'PREVIEW' && <p>{en ? 'Preview only. No notification will be sent.' : '仅作预览，关闭页面即清除，不会发出通知。'}</p>}
    {status && status !== 'READY' && status !== 'PREVIEW' && <button type="button" className="tide-note warning" onClick={notify}><CircleAlert size={17}/>
      <span>{en ? 'Notifications may be muted. Check now.' : '通知可能无法送达，点此检查权限'}</span><ChevronRight size={16}/></button>}
    <button className="tide-cta" disabled={!text.trim() || busy}><Bell size={18}/>{busy ? (en ? 'Saving…' : '保存中…') : (en ? 'Save reminder' : '保存提醒')}</button>
  </form>
}

export function NoteForm({ submit, busy, initial = '' }: { submit: Persist; busy: boolean; initial?: string }) {
  const en = useLanguage() === 'en'
  const [text, setText] = useState(initial)
  return <form className="tide-form" onSubmit={event => {
    event.preventDefault()
    void submit({ operation: 'knowledgeAdd', text: text.trim() }, en ? 'Saved to your library.' : '已存到你的资料库。')
  }}>
    <textarea data-focus={initial.trim() ? undefined : true} maxLength={4000} rows={6} value={text} placeholder={en ? 'A thought, a list, a place to go…' : '一句灵感、一份清单、想去的地方…'}
      aria-label={en ? 'Note' : '随手记内容'} onChange={e => setText(e.target.value)}/>
    <div className="tide-small"><ShieldCheck size={16}/>{en ? 'Saves to this device without sending a message.' : '保存到资料库，不会作为对话发送。'}</div>
    <button className="tide-cta" disabled={!text.trim() || busy}><NotebookPen size={18}/>{en ? 'Save note' : '存下这笔'}</button>
  </form>
}

export function Details({ row, now, edit, submit, busy, chat, more }: {
  row: DayEntry; now: number; edit: () => void; submit: Persist; busy: boolean; chat: () => void; more: () => void
}) {
  const en = useLanguage() === 'en'
  const [confirm, ask] = useState(false)
  const reminder = row.kind === 'reminders' || row.kind === 'routines'
  const task = row.kind === 'tasks'
  return <div className="tide-form">
    <p className="tide-detail-title">{row.title}</p>
    <div className="tide-small">{row.kind === 'routines' ? <Repeat2 size={17}/> : <Clock size={17}/>}
      {[entryLabel(row, now, en), relativeTime(row.at, now, en, true)].filter(Boolean).join(' · ')}</div>
    {row.hint && <p>{row.hint}</p>}
    {row.kind === 'routines' && row.state === 'failed' &&
      <button className="tide-secondary" disabled={busy} onClick={() => void submit({
        operation: 'recurringRetry', id: row.id,
      }, en ? 'Reminder rescheduled.' : '已重新安排。')}>{en ? 'Retry' : '重新安排'}</button>}
    {reminder && row.review && <>
      <button className="tide-cta" disabled={busy} onClick={edit}><Clock size={17}/>{en ? 'Edit reminder' : '修改提醒'}</button>
      {!confirm ? <button className="tide-secondary" onClick={() => ask(true)}><Trash2 size={16}/>{en ? 'Remove' : '移除提醒'}</button>
        : <button className="tide-danger" disabled={busy} onClick={() => void submit({
          operation: row.kind === 'routines' ? 'recurringDelete' : 'reminderDelete', id: row.id, expected: row.review,
        }, en ? 'Reminder removed.' : '已移除这条提醒。')}>{row.kind === 'routines' ? (en ? 'Confirm removing the entire series' : '确认停止并删除所有后续提醒') : (en ? 'Confirm removal' : '确认移除这条提醒')}</button>}
    </>}
    {task && row.revision && <>
      <button className="tide-cta" disabled={busy} onClick={() => void submit({
        operation: 'taskUpdate', id: row.id, expectedState: row.state, expectedRevision: row.revision,
        state: row.state === 'candidate' ? 'open' : 'done',
      }, row.state === 'candidate' ? (en ? 'Added to plan.' : '已加入待办。') : (en ? 'Marked done.' : '已标记完成。'))}>
        <Check size={18}/>{row.state === 'candidate' ? (en ? 'Add to plan' : '加入待办') : (en ? 'Mark done' : '标记完成')}</button>
      <button className="tide-secondary" onClick={edit}><Bell size={17}/>{en ? 'Set reminder' : '安排提醒'}</button>
      <button className="tide-secondary" onClick={more}>{en ? 'See source and other tasks' : '查看依据与更多待办'}</button>
    </>}
    {!task && !reminder && <button className="tide-cta" onClick={chat}>{en ? 'Review in chat' : '回到对话查看'}<ChevronRight size={18}/></button>}
  </div>
}

export function NameForm({ value, save }: { value: string; save: (value: string) => void }) {
  const en = useLanguage() === 'en'
  const [name, setName] = useState(value)
  return <form className="tide-form" onSubmit={event => { event.preventDefault(); save(name.trim()) }}>
    <label>{en ? 'What should I call you?' : '希望小鲸怎么称呼你？'}<input data-focus maxLength={14} value={name} onChange={event => setName(event.target.value)} placeholder={en ? 'Your name' : '你的昵称'}/></label>
    <p>{en ? 'For greetings on this device. Leave blank to remove.' : '只用于本机问候，留空就可以取消。'}</p>
    <button className="tide-cta">{en ? 'Save' : '保存称呼'}</button>
  </form>
}
