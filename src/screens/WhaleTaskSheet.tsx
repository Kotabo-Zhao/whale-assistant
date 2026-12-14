import React, { useEffect, useId, useMemo, useRef, useState } from 'react'
import { AlertTriangle, Play, ShieldAlert, Sparkles, X } from 'lucide-react'
import { t } from '../i18n'
import {
  buildTaskCommand,
  DEFAULT_TASK_PROJECT,
  TASK_TEMPLATES,
  validateTaskGoal,
  validateTaskProject,
  type ClockRouteOption,
  type TaskDraftConfig,
  type TaskMode,
} from './WhaleTaskLogic'
import './WhaleTaskSheet.css'

export interface WhaleTaskSheetProps {
  open: boolean
  initialConfig: TaskDraftConfig
  hasAttachments: boolean
  sending: boolean
  onClose: () => void
  onSubmit: (command: string) => void
}

const CLOCK_ROUTES: Array<{ value: ClockRouteOption; label: string; desc: string }> = [
  {
    value: '',
    label: '仅读取状态（不控屏）',
    desc: '只读取设备或应用设置并生成报告，不打开时钟界面',
  },
  {
    value: '@stopwatch+timer',
    label: '秒表 → 定时器并返回',
    desc: '打开系统时钟依次验证秒表与定时器标签后返回鲸鱼',
  },
  {
    value: '@timer+stopwatch',
    label: '定时器 → 秒表并返回',
    desc: '打开系统时钟依次验证定时器与秒表标签后返回鲸鱼',
  },
]

export function WhaleTaskSheet({
  open,
  initialConfig,
  hasAttachments,
  sending,
  onClose,
  onSubmit,
}: WhaleTaskSheetProps) {
  const initMode = initialConfig.mode
  const initProject = initialConfig.project ? initialConfig.project : DEFAULT_TASK_PROJECT
  const initClockRoute = initialConfig.clockRoute
  const initGoal = initialConfig.goal

  const [mode, setMode] = useState<TaskMode>(initMode)
  const [project, setProject] = useState(initProject)
  const [clockRoute, setClockRoute] = useState<ClockRouteOption>(initClockRoute)
  const [goal, setGoal] = useState(initGoal)
  const [touched, setTouched] = useState(false)

  const sheetRef = useRef<HTMLDivElement | null>(null)
  const previousFocusRef = useRef<HTMLElement | null>(null)
  const titleId = useId()
  const descId = useId()
  const projectInputId = useId()
  const goalInputId = useId()

  useEffect(() => {
    if (!open) return
    setMode(initMode)
    setProject(initProject)
    setClockRoute(initClockRoute)
    setGoal(initGoal)
    setTouched(false)
  }, [open, initMode, initProject, initClockRoute, initGoal])

  useEffect(() => {
    if (!open) return
    previousFocusRef.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null
    const raf = window.requestAnimationFrame(() => {
      sheetRef.current?.focus()
    })
    return () => {
      window.cancelAnimationFrame(raf)
      previousFocusRef.current?.focus()
    }
  }, [open])

  const projectError = useMemo(() => validateTaskProject(project), [project])
  const goalError = useMemo(() => validateTaskGoal(goal), [goal])
  const hasLeadingAt = /^\s*[@/／]/.test(goal)
  const isValid = !projectError && !goalError
  const showGoalError = [touched, goal.length > 0].some(Boolean) && Boolean(goalError)
  const submitDisabled = [sending, !isValid, hasAttachments].some(Boolean)

  if (!open) return null

  const handleConfirm = (event: React.FormEvent) => {
    event.preventDefault()
    setTouched(true)
    if (submitDisabled) return
    const command = buildTaskCommand({
      mode,
      project,
      clockRoute: mode === 'execute' ? clockRoute : '',
      goal,
    })
    onSubmit(command)
  }

  return (
    <div
      className="whale-task-backdrop"
      onClick={event => {
        if (event.target === event.currentTarget) onClose()
      }}
      onKeyDown={event => {
        if (event.key === 'Escape') {
          event.stopPropagation()
          onClose()
        }
      }}
    >
      <div
        ref={sheetRef}
        tabIndex={-1}
        className="whale-task-sheet"
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
      >
        <div className="whale-task-handle-bar" aria-hidden="true">
          <span className="whale-task-handle" />
        </div>

        <header className="whale-task-header">
          <div className="whale-task-header-text">
            <h2 id={titleId} className="whale-task-title">
              {t('发起任务')}
            </h2>
            <p id={descId} className="whale-task-subtitle">
              {t('无需记忆斜杠命令，确认后将按选定模式执行；取消不会改动当前草稿')}
            </p>
          </div>
          <button
            type="button"
            className="whale-task-close-btn"
            aria-label={t('关闭')}
            onClick={onClose}
          >
            <X size={16} />
          </button>
        </header>

        <form className="whale-task-form" onSubmit={handleConfirm}>
          <div className="whale-task-body">
            <div className="whale-task-field">
              <span className="whale-task-label">{t('任务模式')}</span>
              <div className="whale-task-mode-group" role="group" aria-label={t('任务模式')}>
                <button
                  type="button"
                  className={`whale-task-mode-btn${mode === 'execute' ? ' is-active' : ''}`}
                  aria-pressed={mode === 'execute'}
                  onClick={() => setMode('execute')}
                >
                  <Play size={14} aria-hidden="true" />
                  <span>{t('自主执行')}</span>
                </button>
                <button
                  type="button"
                  className={`whale-task-mode-btn${mode === 'mission' ? ' is-active' : ''}`}
                  aria-pressed={mode === 'mission'}
                  onClick={() => setMode('mission')}
                >
                  <Sparkles size={14} aria-hidden="true" />
                  <span>{t('项目推演')}</span>
                </button>
              </div>
            </div>

            <div className="whale-task-field">
              <span className="whale-task-label">{t('快捷模板')}</span>
              <div className="whale-task-templates">
                {TASK_TEMPLATES.map(tpl => (
                  <button
                    key={tpl.id}
                    type="button"
                    className="whale-task-tpl-chip"
                    onClick={() => {
                      setMode(tpl.mode)
                      setClockRoute(tpl.clockRoute)
                      setGoal(tpl.goal)
                    }}
                  >
                    {t(tpl.label)}
                  </button>
                ))}
              </div>
            </div>

            <div className="whale-task-field">
              <label className="whale-task-label" htmlFor={projectInputId}>
                {t('项目名称')}
              </label>
              <input
                id={projectInputId}
                type="text"
                className="whale-task-input"
                value={project}
                onChange={e => setProject(e.target.value)}
                placeholder={DEFAULT_TASK_PROJECT}
                autoComplete="off"
                spellCheck={false}
              />
              {projectError && (
                <p className="whale-task-error" role="alert">
                  {t(projectError)}
                </p>
              )}
            </div>

            <div className="whale-task-field">
              <label className="whale-task-label" htmlFor={goalInputId}>
                {t('任务目标')}
              </label>
              <textarea
                id={goalInputId}
                rows={3}
                className="whale-task-textarea"
                value={goal}
                onChange={e => setGoal(e.target.value)}
                placeholder={
                  mode === 'execute'
                    ? t('例如：检查电量和当前应用主题，并生成报告')
                    : t('例如：结合项目约束分步推导并复核方案')
                }
              />
              {hasLeadingAt && (
                <p className="whale-task-warn">
                  {t('目标开头的 @ 或 / 会自动转为全角符号，防止误触发控屏或命令注入。')}
                </p>
              )}
              {showGoalError && goalError && (
                <p className="whale-task-error" role="alert">
                  {t(goalError)}
                </p>
              )}
            </div>

            {mode === 'execute' && (
              <div className="whale-task-field">
                <span className="whale-task-label">{t('控屏路线')}</span>
                <div className="whale-task-routes" role="group" aria-label={t('控屏路线')}>
                  {CLOCK_ROUTES.map(route => {
                    const active = clockRoute === route.value
                    const routeKey = route.value ? route.value : 'none'
                    return (
                      <button
                        key={routeKey}
                        type="button"
                        className={`whale-task-route-card${active ? ' is-active' : ''}`}
                        aria-pressed={active}
                        onClick={() => setClockRoute(route.value)}
                      >
                        <strong>{t(route.label)}</strong>
                        <span>{t(route.desc)}</span>
                      </button>
                    )
                  })}
                </div>
              </div>
            )}

            {hasAttachments && (
              <div className="whale-task-alert" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <span>{t('当前草稿包含图片或文档附件，任务指令仅支持纯文字，请先移除附件后再发起任务。')}</span>
              </div>
            )}

            <div className="whale-task-disclosure">
              <div className="whale-task-disclosure-title">
                <ShieldAlert size={14} aria-hidden="true" />
                <span>{t('数据、存档与费用说明')}</span>
              </div>
              <ul>
                <li>
                  {t('发送数据：任务目标、该项目已存约束、所选观测摘要与失败原因会发送给当前配置的模型服务。')}
                </li>
                <li>
                  {mode === 'execute'
                    ? t('存档与费用：报告会写入应用私有目录 WhaleReports/run-<UUID>.md；最多 3 次规划与 1 次报告推理，可能产生模型费用。')
                    : t('存档与费用：推演结果保存在当前会话；最多调用模型 7 次进行规划、分步分析与独立复核，可能产生模型费用。')}
                </li>
                <li>
                  {mode === 'execute' && clockRoute
                    ? t('权限提示：控屏路线需要开启对应版本的无障碍服务并在应用白名单中允许系统时钟；不会上传屏幕截图。')
                    : t('权限提示：仅读取本机状态或执行纯文本推演，不会尝试控屏，也不会上传屏幕截图。')}
                </li>
              </ul>
            </div>
          </div>

          <footer className="whale-task-footer">
            <p className="whale-task-footer-summary" aria-live="polite">
              {mode === 'mission'
                ? t('仅推演 · 最多7次模型调用')
                : clockRoute
                  ? t('指定时钟路线 · 保存报告 · 可能产生模型费用')
                  : t('不控屏 · 保存报告 · 可能产生模型费用')}
            </p>
            <div className="whale-task-footer-actions">
              <button
                type="button"
                className="whale-task-btn is-secondary"
                onClick={onClose}
              >
                {t('取消')}
              </button>
              <button
                type="submit"
                className="whale-task-btn is-primary"
                disabled={submitDisabled}
              >
                {sending
                  ? t('任务执行中…')
                  : mode === 'execute'
                    ? t('确认并执行')
                    : t('确认并推演')}
              </button>
            </div>
          </footer>
        </form>
      </div>
    </div>
  )
}