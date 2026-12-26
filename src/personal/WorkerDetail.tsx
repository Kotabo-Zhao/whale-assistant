import { useCallback, useEffect, useRef, useState, type MutableRefObject } from 'react'
import { ArrowUp, Check, ChevronRight, Copy, LoaderCircle, Pencil, RefreshCw, Square } from 'lucide-react'
import { useLanguage } from '../i18n'
import { ChatMarkdown } from '../chat/ChatMarkdown'
import { copyTextToClipboard } from '../chat/clipboard'
import { useVisiblePoll } from '../chat/useVisiblePoll'
import type { RuntimeBridge } from '../platform/types'
import { Sheet } from './Sheet'
import { workerFrom, workerLabel, workerSubtitle, workerTime, type Worker } from './workers'
import './workers.css'

export function WorkerRow({ item, onOpen, compact = false }: {
  item: Worker; onOpen: () => void; compact?: boolean
}) {
  const en = useLanguage() === 'en'
  const title = item.title || (en ? 'Background task' : '后台任务')
  const state = workerLabel(item.status, en)
  const subtitle = workerSubtitle(item, en)
  const time = !compact && workerTime(item.updated, en)
  return <button type="button" className={compact ? 'job-row is-compact' : 'job-row'} onClick={onOpen}>
    <span className="job-row-text">
      <span className="job-row-top"><strong>{title}</strong>
        <span className="job-status" data-state={item.status} data-group={item.group}>{state}</span>
      </span>
      {subtitle !== state && (!compact || item.question) && <small>{subtitle}</small>}
      {time && <time>{time}</time>}
    </span>
    <ChevronRight size={17} aria-hidden="true"/>
  </button>
}

export function WorkerDetail({ bridge, initial, drafts, onClose, changed, onBusy, onEdit }: {
  bridge: RuntimeBridge; initial: Worker; drafts: MutableRefObject<Map<string, string>>
  onClose: () => void; changed: () => void; onBusy?: (value: boolean) => void
  onEdit?: (goal: string) => void
}) {
  const en = useLanguage() === 'en'
  const [item, setItem] = useState(initial)
  const key = item.id + '/' + (item.runId || '')
  const [reply, setReply] = useState(() => drafts.current.get(key) ?? '')
  const [loaded, setLoaded] = useState(false)
  const [unavailable, setUnavailable] = useState(false)
  const [changedRun, setChangedRun] = useState(false)
  const [busy, setBusy] = useState(false)
  const [queuedAt, setQueuedAt] = useState<number>()
  const [failure, setFailure] = useState('')
  const [receipt, setReceipt] = useState('')
  const lock = useRef(false)
  const version = useRef(0)
  const run = useRef(initial.runId)
  const active = useRef(true)
  useEffect(() => {
    active.current = true
    return () => { active.current = false; onBusy?.(false) }
  }, [onBusy])
  const read = useCallback(async () => {
    if (document.hidden || lock.current) return
    const ticket = ++version.current
    try {
      const next = workerFrom(await bridge.companionDashboard({ operation: 'workerDetail', id: initial.id, offset: 0 }))
      if (!active.current || ticket !== version.current) return
      if (!next || next.id !== initial.id) throw new Error('Unavailable task')
      if (run.current && run.current !== next.runId) {
        setChangedRun(true)
        return
      }
      // A receipt may arrive before the first snapshot has a run ID.
      if (next.runId && !run.current) setReply(drafts.current.get(next.id + '/' + next.runId) ?? '')
      run.current = next.runId
      setItem(next)
      setLoaded(true)
      setUnavailable(false)
    } catch {
      if (active.current && ticket === version.current) setUnavailable(true)
    }
  }, [bridge, initial.id, drafts])
  useVisiblePoll(!changedRun && (!loaded || item.group !== 'finished'), 2400, read)

  const update = (value: string) => {
    setReply(value)
    if (value) drafts.current.set(key, value)
    else drafts.current.delete(key)
  }
  const disabled = busy || changedRun || !loaded || unavailable || (queuedAt != null && queuedAt === item.writeSeq)
  const canAnswer = item.canReply || item.canResume
  const send = async (stop: boolean) => {
    const message = stop ? '' : reply.trim()
    if (lock.current || disabled || (stop ? !item.canStop : !canAnswer || !message || message.length > 600)) return
    if (!item.runId && item.writeSeq == null) return
    lock.current = true
    version.current++
    onBusy?.(true)
    setBusy(true)
    setFailure('')
    setReceipt('')
    const action = stop ? 'cancel' : item.canResume ? 'resume' : !item.runId && item.question ? 'reply' : 'add'
    try {
      const result = await bridge.companionDashboard({
        operation: 'workerControl', id: item.id, action, task: message,
        ...(item.runId ? { runId: item.runId } : { expectedWriteSeq: item.writeSeq }),
      })
      if (!active.current) return
      if (result.ok !== true) {
        setFailure(en ? 'The task has changed. Check the latest status.' : '任务状态已变化，请查看最新进度。')
        return
      }
      setLoaded(false)
      update('')
      if (result.queued === true) {
        setQueuedAt(item.writeSeq)
        setReceipt(en ? 'Request queued. Waiting for the task.' : '请求已排队，正在等待任务响应。')
      } else if (item.canResume) {
        run.current = undefined
        setReceipt(en ? 'Task resumed' : '已继续处理')
      } else {
        setReceipt(stop ? (en ? 'Task stopped' : '已停止这项任务') : (en ? 'Sent to this task' : '已把补充要求交给这项任务'))
      }
    } catch {
      if (active.current) setFailure(en ? 'Could not confirm. Check the task before trying again.' : '暂时无法确认，请先看最新进度再重试。')
    } finally {
      lock.current = false
      if (active.current) {
        setBusy(false)
        onBusy?.(false)
        changed()
        void read()
      }
    }
  }
  const copy = async () => {
    const ok = await copyTextToClipboard(item.output)
    setReceipt(ok ? (en ? 'Copied' : '已复制') : (en ? 'Select and hold to copy.' : '请长按正文选择复制。'))
  }
  const output = item.output && item.output !== item.question && item.output !== item.step
  const updated = workerTime(item.updated, en)
  return <Sheet title={en ? 'Task details' : '任务详情'} onClose={onClose} busy={busy} manageBack={!onBusy}>
    <div className="tide-form job-detail">
      <div className="job-row-top">
        <strong className="tide-detail-title">{item.title || (en ? 'Background task' : '后台任务')}</strong>
        <span className="job-status" data-state={item.status} data-group={item.group}>{workerLabel(item.status, en)}</span>
      </div>
      {updated && <time>{en ? 'Updated ' : '更新于 '}{updated}</time>}
      {item.userRequest && item.userRequest !== item.title && <details className="tide-more">
        <summary>{en ? 'Original request' : '查看原始要求'}</summary>
        <p className="job-request">{item.userRequest}</p>
      </details>}
      {item.question && <p className="tide-note">{item.question}</p>}
      {!item.question && item.step && item.group === 'active' && <p>{item.step}</p>}
      {changedRun ? <p role="alert">{en ? 'A new run started. Reopen the task to see it.' : '这项任务已经重新开始，请重新打开查看。'}</p>
        : unavailable ? <div className="job-retry">
          <p>{item.pending ? (en ? 'Waiting for the task to start.' : '正在等任务开始。') :
            en ? 'Only the last known status is available.' : '暂时只能看到上次的状态。'}</p>
          <button type="button" className="tide-secondary" onClick={() => void read()}><RefreshCw size={15}/>{en ? 'Retry' : '刷新'}</button>
        </div> : !loaded && <LoaderCircle size={18} className="spin" aria-label={en ? 'Loading' : '读取中'}/>}
      {output && <div className="job-output">
        <ChatMarkdown text={item.output} className="job-markdown"/>
        <button type="button" onClick={() => void copy()}><Copy size={15}/>{en ? 'Copy' : '复制内容'}</button>
      </div>}
      {canAnswer && <label>{item.canResume ? (en ? 'How should I continue?' : '接下来怎么做') :
        item.question ? (en ? 'Your reply' : '你的回复') : (en ? 'Add instructions' : '补充要求')}
        <textarea rows={2} value={reply} onChange={event => update(event.target.value)} disabled={busy}
          placeholder={en ? 'Only sent to this task' : '只发给这项任务'}/>
      </label>}
      {canAnswer && reply.trim().length > 600 && <p role="alert">{en ? 'Use up to 600 characters.' : '请把这条补充控制在 600 字以内。'}</p>}
      {failure && <p role="alert">{failure}</p>}
      {receipt && <div className="tide-note" role="status"><Check size={16}/>{receipt}</div>}
      {canAnswer && <button className="tide-cta" type="button" disabled={disabled || !reply.trim() || reply.trim().length > 600}
        onClick={() => void send(false)}><ArrowUp size={18}/>{item.canResume ? (en ? 'Resume' : '继续处理') :
          item.question ? (en ? 'Reply' : '回复') : (en ? 'Send instructions' : '发送补充')}</button>}
      {item.canStop && <button type="button" className="tide-danger" disabled={disabled} onClick={() => void send(true)}>
        <Square size={14}/>{en ? 'Stop this task' : '停止这项任务'}</button>}
      {onEdit && item.userRequest && ['completed', 'cancelled', 'failed'].includes(item.status) &&
        <button className="tide-secondary" type="button" disabled={disabled} onClick={() => onEdit(item.userRequest)}>
          <Pencil size={16}/>{en ? 'Edit as a new task' : '编辑为新任务'}
        </button>}
    </div>
  </Sheet>
}
