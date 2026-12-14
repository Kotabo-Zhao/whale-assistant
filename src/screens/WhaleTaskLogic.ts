export type TaskMode = 'execute' | 'mission'

export type ClockRouteOption = '' | '@stopwatch+timer' | '@timer+stopwatch'

export interface TaskDraftConfig {
  mode: TaskMode
  project: string
  clockRoute: ClockRouteOption
  goal: string
}

export interface TaskTemplate {
  id: 'device' | 'app' | 'mission'
  label: string
  mode: TaskMode
  clockRoute: ClockRouteOption
  goal: string
}

export const DEFAULT_TASK_PROJECT = 'Daily'

export const TASK_TEMPLATES: readonly TaskTemplate[] = [
  {
    id: 'device',
    label: '设备体检',
    mode: 'execute',
    clockRoute: '',
    goal: '检查电量、充电状态和媒体音量，并生成报告',
  },
  {
    id: 'app',
    label: '应用检查',
    mode: 'execute',
    clockRoute: '',
    goal: '检查当前应用风格、主题和语言设置，并生成报告',
  },
  {
    id: 'mission',
    label: '分步推演',
    mode: 'mission',
    clockRoute: '',
    goal: '梳理当前目标的约束条件、关键步骤与风险检查清单',
  },
]

export function validateTaskProject(project: string): string | null {
  const trimmed = project.trim()
  if (!trimmed) return '项目名不能为空'
  if (trimmed.length > 32) return '项目名不能超过 32 个字符'
  if (!/^[\p{L}\p{N}_-]+$/u.test(trimmed)) {
    return '项目名仅支持 1-32 个字母、数字、下划线或短横线'
  }
  return null
}

export function sanitizeTaskGoal(goal: string): string {
  const singleLine = goal.replace(/[\r\n]+/g, ' ').replace(/\s+/g, ' ').trim()
  if (!singleLine) return ''
  return singleLine.replace(/^[@/／]+/, match => '＠'.repeat(match.length))
}

export function validateTaskGoal(goal: string): string | null {
  const trimmed = goal.trim()
  if (!trimmed) return '请填写任务目标或点选上方模板'
  if (trimmed.length > 2000) return '任务目标过长，请精简至 2000 字以内'
  return null
}

export function buildTaskCommand(config: TaskDraftConfig): string {
  const project = config.project.trim()
  const safeGoal = sanitizeTaskGoal(config.goal)
  if (config.mode === 'mission') {
    return `/mission ${project} ${safeGoal}`.trim()
  }
  const routePart = config.clockRoute ? ` ${config.clockRoute}` : ''
  return `/execute ${project}${routePart} ${safeGoal}`.trim()
}

export function parseTaskCommand(raw: string): TaskDraftConfig | null {
  const normalized = raw.trim().replace(/^／/, '/')
  const match = /^\/(execute|mission)\s+(\S+)(?:\s+([\s\S]+))?$/i.exec(normalized)
  if (!match) return null

  const mode = match[1].toLowerCase() as TaskMode
  const project = match[2].trim() || DEFAULT_TASK_PROJECT
  let rest = (match[3] ?? '').trim()
  let clockRoute: ClockRouteOption = ''

  if (mode === 'execute' && rest.startsWith('@')) {
    const firstSpace = rest.search(/\s/)
    const token = firstSpace === -1 ? rest : rest.slice(0, firstSpace)
    if (token === '@stopwatch+timer' || token === '@timer+stopwatch') {
      clockRoute = token
      rest = firstSpace === -1 ? '' : rest.slice(firstSpace + 1).trim()
    } else if (token.startsWith('@')) {
      rest = firstSpace === -1 ? '' : rest.slice(firstSpace + 1).trim()
    }
  }

  return {
    mode,
    project,
    clockRoute,
    goal: rest.replace(/^＠+/, '@'),
  }
}

export type TaskOutcomeStatus = 'verified' | 'partial' | 'failed' | 'cancelled' | 'neutral'

export interface TaskOutcomeReceipt {
  status: TaskOutcomeStatus
  mode: TaskMode
  project: string
  headline: string
  details: string[]
  filePath?: string
  suggestion?: string
}

function buildFailureSuggestion(reasonText: string, status: TaskOutcomeStatus): string {
  if (status === 'cancelled') {
    return '任务已停止，已完成的前置观测不会撤销；可点击「编辑后重试」调整后重新发起。'
  }
  if (/系统时钟未加入白名单/.test(reasonText)) {
    return '请在应用白名单中允许系统时钟，或改选「仅读取状态（不控屏）」。'
  }
  if (/无障碍服务未连接/.test(reasonText)) {
    return '请在系统设置中开启对应版本的鲸鱼无障碍服务，或改选「仅读取状态（不控屏）」。'
  }
  if (/未确认返回鲸鱼|无法确认|无法启动系统时钟/.test(reasonText)) {
    return '请保持系统时钟可正常切换且屏幕可见，或改选「仅读取状态（不控屏）」。'
  }
  if (/报告回读不一致/.test(reasonText)) {
    return '请在「AI 工作目录」对照待核对路径检查文件内容，确认后再重新发起。'
  }
  if (/模型|密钥|中断|请求|超时|网络/.test(reasonText)) {
    return '请检查 AI 模型配置、密钥与网络连接后，点击「编辑后重试」。'
  }
  if (status === 'partial') {
    return '部分步骤未完成，已验证的结果与报告已保留；可按提示处理受阻项后编辑重试。'
  }
  return '请检查项目名、目标描述与设备权限，调整后点击「编辑后重试」。'
}

export function parseTaskOutcome(
  commandText: string,
  replyText: string,
  opts?: { cancelled?: boolean; error?: boolean },
): TaskOutcomeReceipt | null {
  const parsedCmd = parseTaskCommand(commandText)
  if (!parsedCmd) return null

  const rawReply = replyText.trimStart()
  // 仅检查原生输出 --- 分隔符之前的头部，绝不把模型正文当成原生验证成功
  const nativeHeader = rawReply.split(/\r?\n-{3,}\r?\n/)[0].trim()
  const lines = nativeHeader
    .split(/\r?\n/)
    .map(l => l.trim())
    .filter(Boolean)
  const firstLine = lines[0] ?? ''

  let filePath: string | undefined
  for (const line of lines) {
    const pathMatch = /^(?:已回读文件|待核对路径)[：:]\s*`?([^`\n]+?)`?$/.exec(line)
    if (pathMatch) {
      filePath = pathMatch[1].trim()
      break
    }
  }

  const details = lines
    .slice(1)
    .filter(l => !/^(?:已回读文件|待核对路径)[：:]/.test(l))
    .map(l => l.replace(/^-\s*/, ''))

  if (opts?.cancelled || /^执行未完成\s*·\s*已停止/.test(firstLine) || /^(?:已停止|任务已停止|已取消)/.test(firstLine)) {
    return {
      status: 'cancelled',
      mode: parsedCmd.mode,
      project: parsedCmd.project,
      headline: firstLine || '任务已停止',
      details,
      filePath,
      suggestion: buildFailureSuggestion(nativeHeader, 'cancelled'),
    }
  }

  if (opts?.error) {
    return {
      status: 'failed',
      mode: parsedCmd.mode,
      project: parsedCmd.project,
      headline: firstLine || '任务执行失败',
      details,
      filePath,
      suggestion: buildFailureSuggestion(nativeHeader, 'failed'),
    }
  }

  if (parsedCmd.mode === 'execute') {
    if (firstLine === '已执行并验证' || /^已执行并验证(?:\s|$|·)/.test(firstLine)) {
      return {
        status: 'verified',
        mode: parsedCmd.mode,
        project: parsedCmd.project,
        headline: firstLine,
        details,
        filePath,
      }
    }
    if (/^部分完成，报告已验证/.test(firstLine) || /^部分完成/.test(firstLine)) {
      return {
        status: 'partial',
        mode: parsedCmd.mode,
        project: parsedCmd.project,
        headline: firstLine,
        details,
        filePath,
        suggestion: buildFailureSuggestion(nativeHeader, 'partial'),
      }
    }
    if (/^执行未完成/.test(firstLine) || /^用法[：:]/.test(firstLine)) {
      return {
        status: 'failed',
        mode: parsedCmd.mode,
        project: parsedCmd.project,
        headline: firstLine,
        details,
        filePath,
        suggestion: buildFailureSuggestion(nativeHeader, 'failed'),
      }
    }
    // 未命中原生成功/部分前缀时，绝不把模型正文误判为成功
    return {
      status: 'failed',
      mode: parsedCmd.mode,
      project: parsedCmd.project,
      headline: '未收到原生验证回执',
      details: firstLine ? [firstLine] : [],
      filePath,
      suggestion: buildFailureSuggestion(nativeHeader, 'failed'),
    }
  }

  // /mission 模式返回的是模型自由文本，绝不默认标为已验证
  if (/^(?:已有未完成的推演|模型请求或本地保存未完成|推演未完成|执行未完成|未完成|用法[：:]|请求或执行中断|中断|无法)/.test(firstLine)) {
    return {
      status: 'failed',
      mode: parsedCmd.mode,
      project: parsedCmd.project,
      headline: firstLine,
      details,
      filePath,
      suggestion: buildFailureSuggestion(nativeHeader, 'failed'),
    }
  }

  return {
    status: 'neutral',
    mode: parsedCmd.mode,
    project: parsedCmd.project,
    headline: '推演回复',
    details: [],
    filePath,
  }
}