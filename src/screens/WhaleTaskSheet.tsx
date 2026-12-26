import { useId, useRef, useState, type FormEvent } from 'react'
import { ArrowUp, ChevronDown, LoaderCircle, Plug } from 'lucide-react'
import { useLanguage, t } from '../i18n'
import { Sheet } from '../personal/Sheet'
import type { RuntimeBridge } from '../platform/types'
import {
  buildTaskCommand, DEFAULT_TASK_PROJECT, TASK_TEMPLATES, validateTaskGoal, validateTaskProject,
  type ClockRouteOption, type TaskDraftConfig, type TaskMode,
} from './WhaleTaskLogic'
import './WhaleTaskSheet.css'

export type TaskForm = Omit<TaskDraftConfig, 'mode'> & { mode: TaskMode | 'background' }

interface Props {
  initial: TaskForm
  bridge: RuntimeBridge
  hasAttachments: boolean
  sending: boolean
  connected: boolean
  connect?: (draft: TaskForm) => void
  onClose: () => void
  onBusy: (value: boolean) => void
  onSubmit: (command: string, display: string) => void
  onStarted: (id: string, title: string) => void
}

export function WhaleTaskSheet({ initial, bridge, hasAttachments, sending, connected, connect,
  onClose, onBusy, onSubmit, onStarted }: Props) {
  const en = useLanguage() === 'en'
  const goalId = useId()
  const [mode, setMode] = useState(initial.mode)
  const [goal, setGoal] = useState(initial.goal)
  const [project, setProject] = useState(initial.project || DEFAULT_TASK_PROJECT)
  const [clockRoute, setRoute] = useState<ClockRouteOption>(initial.clockRoute)
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  const pending = useRef(false)
  const background = mode === 'background'
  const projectError = background ? null : validateTaskProject(project)
  const goalError = validateTaskGoal(goal)
  const needsModel = background && !connected
  const blocked = sending || busy || hasAttachments || !!projectError || !!goalError || (needsModel && !connect)
  const route = mode === 'execute' ? clockRoute : ''
  const routeName = !route ? '' : route === '@timer+stopwatch'
    ? (en ? 'Timer → Stopwatch and back' : '定时器 → 秒表并返回')
    : (en ? 'Stopwatch → Timer and back' : '秒表 → 定时器并返回')
  const description = background
    ? (en ? 'Keep chatting while I work. You can add instructions later.' : '可以继续聊天，随时补充要求。')
    : mode === 'mission'
      ? (en ? 'Planning only · Up to 7 model calls' : '仅推演 · 最多7次模型调用')
      : route ? (en ? 'Checks Clock and saves a report. Model fees may apply.' : '指定时钟路线 · 保存报告 · 可能产生模型费用')
        : (en ? 'Saves a report without controlling the screen. Model fees may apply.' : '不控屏 · 保存报告 · 可能产生模型费用')
  const label = needsModel ? (en ? 'Connect a model' : '连接模型')
    : background ? (en ? 'Start in background' : '开始后台处理')
      : mode === 'mission' ? (en ? 'Run plan' : '确认并推演') : (en ? 'Create report' : '确认并执行')

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (blocked || pending.current) return
    if (needsModel) {
      connect?.({ mode, goal, project, clockRoute })
      return
    }
    if (mode !== 'background') {
      const kind = mode === 'mission' ? (en ? 'Plan' : '分步推演') : (en ? 'Device report' : '设备报告')
      const display = [kind, project.trim(), routeName].filter(Boolean).join(' · ') + '\n' + goal.trim()
      onSubmit(buildTaskCommand({ mode, goal, project, clockRoute: route }), display)
      return
    }
    pending.current = true
    onBusy(true)
    setBusy(true)
    setFailure('')
    try {
      const result = await bridge.companionDashboard({ operation: 'workerSubmit', task: goal.trim(), mode: 'create' })
      const id = typeof result.commandId === 'string' ? result.commandId.trim() : ''
      if (!id || result.ok === false) throw new Error('No receipt')
      onStarted(id, goal.trim())
    } catch {
      setFailure(en ? 'No receipt yet. Check Background tasks before retrying.' : '还没收到回执，请先查看后台任务再重试。')
    } finally {
      pending.current = false
      onBusy(false)
      setBusy(false)
    }
  }

  return <Sheet title={en ? 'New task' : '发起任务'} onClose={onClose} busy={busy} manageBack={false}>
    <form className="tide-form job-form" onSubmit={event => void submit(event)}>
      <div className="job-target">
        <div className="job-target-head">
          <label htmlFor={goalId}>{en ? 'Task' : '任务目标'}</label>
          <div className="job-mode">
            <select aria-label={en ? 'Task mode' : '处理方式'} value={mode} disabled={busy}
              onChange={event => { setMode(event.target.value as TaskForm['mode']); setFailure('') }}>
              <option value="background">{en ? 'Background' : '后台处理'}</option>
              <option value="execute">{en ? 'Device report' : '设备报告'}</option>
              <option value="mission">{en ? 'Plan steps' : '分步推演'}</option>
            </select>
            <ChevronDown size={15} aria-hidden="true"/>
          </div>
        </div>
        <textarea id={goalId} data-focus rows={3} value={goal} disabled={busy} aria-invalid={!!goal && !!goalError}
          placeholder={en ? 'What should I take care of?' : '这件事想让我怎么做？'} onChange={event => setGoal(event.target.value)}/>
      </div>
      {goal && goalError && <p role="alert">{t(goalError)}</p>}
      {!background && !goal.trim() && <div className="tide-chips">{TASK_TEMPLATES.filter(row => row.mode === mode).map(row =>
        <button type="button" key={row.id} onClick={() => setGoal(t(row.goal))}>
          {row.id === 'mission' ? (en ? 'Outline a plan' : '梳理步骤与风险') : t(row.label)}
        </button>)}</div>}
      {!background && <details className="tide-more job-project"
        open={initial.project !== DEFAULT_TASK_PROJECT || !!initial.clockRoute || undefined}>
        <summary>{en ? 'More options' : '更多选项'} · {project}{routeName && ' · ' + routeName}</summary>
        <div className="tide-form">
          <label>{en ? 'Project' : '项目名称'}<input type="text" value={project}
            aria-invalid={!!projectError} onChange={event => setProject(event.target.value)}/></label>
          {mode === 'execute' && <label>{en ? 'Clock check' : '附加检查'}
            <select aria-label={en ? 'Clock check' : '附加检查'} value={clockRoute}
              onChange={event => setRoute(event.target.value as ClockRouteOption)}>
              <option value="">{en ? 'None' : '不操作屏幕'}</option>
              <option value="@stopwatch+timer">{en ? 'Stopwatch → Timer and back' : '秒表 → 定时器并返回'}</option>
              <option value="@timer+stopwatch">{en ? 'Timer → Stopwatch and back' : '定时器 → 秒表并返回'}</option>
            </select>
          </label>}
        </div>
      </details>}
      {projectError && <p role="alert">{t(projectError)}</p>}
      <p className="job-scope">{description}</p>
      {hasAttachments && <p role="alert">{en ? 'Remove the attachments to start a text task.' : '请先移除附件后再发起任务。'}</p>}
      {needsModel && <p className="tide-note">{en ? 'Your draft stays here until you start the task.' : '连接后会保留草稿，等你点开始。'}</p>}
      {failure && <p role="alert">{failure}</p>}
      <button className="tide-cta" type="submit" disabled={blocked}>
        {busy ? <LoaderCircle className="spin" size={18}/> : needsModel ? <Plug size={18}/> : <ArrowUp size={18}/>}
        {busy ? (en ? 'Starting…' : '正在发起…') : label}
      </button>
    </form>
  </Sheet>
}
