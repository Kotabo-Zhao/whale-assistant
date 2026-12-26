import { t } from '../i18n'

/**
 * 把引擎阶段和工具名收成一句给用户看的状态。
 * 只返回固定短句，不把工具名、JSON 或模型思考原文露出去。
 */

export const WORK_PHRASES = [
  '正在想',
  '正在查资料',
  '正在读网页',
  '正在整理结果',
  '正在等你确认',
  '正在调整',
  '正在停下来',
  '正在写东西',
  '正在看屏幕',
  '正在安排后台',
  '正在处理附件',
  '正在转写语音',
  '正在制作文件',
] as const

export type WorkPhrase = (typeof WORK_PHRASES)[number]

/** 不进设置页。只有手动把这个键写成 1 时，调试才看得到思考原文，默认关。 */
export const DEBUG_REASONING_STORAGE_KEY = 'whale.debug.showReasoning'

const TOOL_SOURCE = 'whale_[a-z0-9_]+|mcp__[a-z0-9_]+'

export function isWorkPhrase(value: string): value is WorkPhrase {
  return (WORK_PHRASES as readonly string[]).includes(value)
}

export function debugReasoningEnabled(): boolean {
  try {
    return window.localStorage.getItem(DEBUG_REASONING_STORAGE_KEY) === '1'
  } catch {
    return false
  }
}

export function phraseForTool(tool: string): WorkPhrase {
  const name = tool.trim().toLowerCase()
  if (!name || name === 'whale_call') return '正在想'
  if (/web_fetch|web_render|image_search|browser/.test(name)) return '正在读网页'
  if (/web_search|recall|memory|knowledge|owner|search/.test(name)) return '正在查资料'
  if (name === 'whale_html_to_pdf') return '正在制作文件'
  if (/code_|py_|file_|html_to_pdf|remote_exec/.test(name)) return '正在写东西'
  if (/phone|virtual_screen|screen/.test(name)) return '正在看屏幕'
  if (/worker|execution_router/.test(name)) return '正在安排后台'
  if (/secretary|calendar|todo|goal|schedule/.test(name)) return '正在整理结果'
  if (/mcp/.test(name)) return '正在查资料'
  return '正在想'
}

function toolsIn(text: string): string[] {
  return [...text.matchAll(new RegExp(TOOL_SOURCE, 'gi'))].map(match => match[0])
}

function hasTool(text: string): boolean {
  return new RegExp(TOOL_SOURCE, 'i').test(text)
}

function phraseFromToolText(text: string): WorkPhrase | null {
  const names = toolsIn(text)
  const specific = names.find(name => name.toLowerCase() !== 'whale_call')
  if (specific) return phraseForTool(specific)
  if (names.length > 0) return '正在想'
  return null
}

function phraseForCategory(category: string, text: string): WorkPhrase {
  const cat = category.trim().toLowerCase()
  if (cat === 'confirm' || text.includes('确认')) return '正在等你确认'
  if (cat === 'web') {
    if (/抓取|渲染|网页|fetch|render|读/.test(text)) return '正在读网页'
    return '正在查资料'
  }
  if (cat === 'memory') return '正在查资料'
  if (cat === 'code' || cat === 'file') return '正在写东西'
  if (cat === 'phone') return '正在看屏幕'
  if (cat === 'worker') return text.includes('并行') ? '正在查资料' : '正在安排后台'
  if (cat === 'tasks') return '正在整理结果'
  if (cat === 'analyzing' || cat === 'synthesizing') return '正在整理结果'
  return '正在想'
}

/** 引擎阶段、工具名或一段可能夹着工具名的原文 → 固定短句。空字符串返回 null，交给调用方决定。 */
export function phraseFromPhase(raw: string): WorkPhrase | null {
  const value = raw.trim()
  if (!value) return null
  const lower = value.toLowerCase()
  if (lower === 'cancelling' || value.includes('中止') || value.includes('停下')) return '正在停下来'
  if (lower === 'steering' || lower === 'restarting' || value.includes('调整')) return '正在调整'
  if (value.startsWith('step:')) return '正在整理结果'

  const sep = value.indexOf('|')
  const category = sep >= 0 ? value.slice(0, sep).trim() : ''
  const text = (sep >= 0 ? value.slice(sep + 1) : value).trim()
  if (isWorkPhrase(text)) return text
  const dotIdx = text.indexOf(' · ')
  if (dotIdx > 0) {
    const head = text.slice(0, dotIdx).trim()
    if (isWorkPhrase(head)) return head
  }
  if (category === 'confirm' || lower === 'approval') return '正在等你确认'
  if (category === 'analyzing' || category === 'synthesizing' || lower === 'synthesizing' || lower.startsWith('analyzing')) {
    return '正在整理结果'
  }
  const fromTool = phraseFromToolText(text) || phraseFromToolText(value)
  if (fromTool) return fromTool
  if (value.includes('{') || value.includes('[') || value.includes('}')) {
    return category ? phraseForCategory(category, text) : '正在想'
  }
  if (category) return phraseForCategory(category, text)
  if (/^(web|memory|file|code|phone|worker|tasks|confirm)$/.test(lower)) return phraseForCategory(lower, '')
  if (lower === 'thinking' || lower === 'reasoning') return '正在想'
  if (value.includes('生成') || value.includes('汇总') || value.includes('分析')) return '正在整理结果'
  if (value.includes('推理') || value.includes('规划') || value.includes('理解')) return '正在想'
  if (value.includes('确认')) return '正在等你确认'
  if (value.includes('并行')) return '正在查资料'
  return '正在想'
}

export function workStatusLabel(input: {
  phase?: string
  tool?: string
  approvalPending?: boolean
}): WorkPhrase {
  if (input.phase === 'cancelling') return '正在停下来'
  if (input.approvalPending) return '正在等你确认'
  const fromPhase = input.phase ? phraseFromPhase(input.phase) : null
  if (fromPhase) return fromPhase
  if (input.tool) return phraseForTool(input.tool)
  return '正在想'
}

export function phraseCategory(phrase: WorkPhrase): string {
  switch (phrase) {
    case '正在查资料':
      return 'memory'
    case '正在读网页':
      return 'web'
    case '正在整理结果':
      return 'analyzing'
    case '正在写东西':
      return 'code'
    case '正在看屏幕':
      return 'phone'
    case '正在安排后台':
      return 'worker'
    default:
      return 'thinking'
  }
}

/** 步骤标签里如果夹着工具名或 JSON，换成短句；本来就是人话就原样留下。 */
export function visibleStepLabel(label: string, tool = ''): string {
  const clean = label.trim()
  if (!clean) return tool ? phraseForTool(tool) : ''
  if (hasTool(clean) || /^[{[]/.test(clean)) {
    const found = toolsIn(clean).find(name => name.toLowerCase() !== 'whale_call')
    return phraseForTool(found || tool || clean)
  }
  const reminder = /^(已设提醒|已有提醒|已修改提醒)( · \d{4}-\d\d-\d\d \d\d:\d\d)?( · 请检查通知设置)?$/.exec(clean)
  if (reminder) return t(reminder[1]) + (reminder[2] ?? '') + (reminder[3] ? ' · ' + t('请检查通知设置') : '')
  if (['查看提醒', '设置提醒', '修改提醒', '已添加待办', '需要明确提醒时间', '查询秘书事项',
    '查看记忆', '记忆待确认', '已记住这条信息', '已保存记忆', '核对记忆和资料', '查找资料',
    '已存入资料库', '资料库中已有这条笔记'].includes(clean)) return t(clean)
  return clean
}

export function visibleApprovalSummary(summary: string): string {
  const raw = summary.trim()
  if (!raw) return '这项操作要等你点头才会执行。'
  if (hasTool(raw) || /[{[]/.test(raw)) {
    const draft = raw
      .split(/[：:]/)
      .slice(1)
      .join('：')
      .replace(new RegExp(TOOL_SOURCE, 'gi'), '')
      .replace(/[{}"[\]]/g, '')
      .trim()
    return draft ? `请确认：${draft.slice(0, 80)}` : '这项操作要等你点头才会执行。'
  }
  return raw
}

export function localizeWorkLine(line: string): string {
  switch (line) {
    case '准备执行':
      return t('准备执行')
    case '排队等待槽位':
      return t('排队中')
    case '正在想':
      return t('正在想')
    case '正在查资料':
      return t('正在查资料')
    case '正在读网页':
      return t('正在读网页')
    case '正在整理结果':
      return t('正在整理结果')
    case '正在等你确认':
      return t('正在等你确认')
    case '正在调整':
      return t('正在调整')
    case '正在停下来':
      return t('正在停下来')
    case '正在写东西':
      return t('正在写东西')
    case '正在看屏幕':
      return t('正在看屏幕')
    case '正在处理附件':
      return t('正在处理附件')
    case '正在转写语音':
      return t('正在转写语音')
    case '正在制作文件':
      return t('正在制作文件')
    case '正在安排后台':
      return t('正在安排后台')
    default:
      return line
  }
}

/** 后台任务步骤：工具名收成短句，已经是人话的状态（排队、已完成）保持原样。 */
export function visibleWorkerStep(raw: string): string {
  const value = raw.trim()
  if (!value) return ''
  if (hasTool(value) || value.includes('{') || value.includes('[')) {
    return phraseFromPhase(value) || '正在想'
  }
  if (isWorkPhrase(value)) return value
  const stage = /^阶段\s*\d+\s*·\s*(.+)$/.exec(value)
  if (stage && isWorkPhrase(stage[1].trim())) return value
  if (/第\s*\d+\s*轮/.test(value) || value.includes('执行工具') || value.startsWith('step:')) {
    return phraseFromPhase(value) || '正在想'
  }
  return value
}

/** 从实时阶段或步骤提取干净的真实状态副摘要（域名、查询词、文件名、并行项数等），绝不泄露工具名或 JSON。 */
export function workStatusDetail(input: {
  phase?: string
  stepLabel?: string
  stepCount?: number
  approvalPending?: boolean
}): string {
  if (input.phase === 'cancelling' || input.phase === 'steering') return ''
  if (input.approvalPending) return '等待你的操作'
  const rawPhase = (input.phase || '').trim()
  if (rawPhase) {
    const sep = rawPhase.indexOf('|')
    const body = (sep >= 0 ? rawPhase.slice(sep + 1) : rawPhase).trim()
    const dotIdx = body.indexOf(' · ')
    if (dotIdx > 0) {
      const tail = body.slice(dotIdx + 3).trim()
      if (tail && !hasTool(tail) && !/[{}[\]]/.test(tail)) {
        return tail.slice(0, 22)
      }
    }

  }
  const step = (input.stepLabel || '').trim()
  if (step && !hasTool(step) && !/[{}[\]]/.test(step) && !isWorkPhrase(step) && step.length <= 22) {
    return step
  }
  if ((input.stepCount ?? 0) > 1 && rawPhase.toLowerCase().includes('synthesiz')) {
    return `已汇总 ${input.stepCount} 步结果`
  }
  return ''
}

/** 结合引擎原始分类与主短语决定最贴切的状态动画图标。 */
export function workStatusCategory(input: { phase?: string; phrase: WorkPhrase }): string {
  const raw = (input.phase || '').trim().toLowerCase()
  const sep = raw.indexOf('|')
  const cat = sep >= 0 ? raw.slice(0, sep).trim() : raw
  if (
    cat === 'reasoning' ||
    cat === 'analyzing' ||
    cat === 'code' ||
    cat === 'web' ||
    cat === 'file' ||
    cat === 'memory' ||
    cat === 'tasks' ||
    cat === 'phone' ||
    cat === 'worker'
  ) {
    return cat
  }
  return phraseCategory(input.phrase)
}

// Fixed artwork only. Engine details never become SVG paths or CSS selectors.
export const signals = {
  正在处理附件: 'upload', 正在转写语音: 'dictate', 正在制作文件: 'document',
  正在想: 'think', 正在查资料: 'search', 正在读网页: 'read', 正在整理结果: 'sort',
  正在等你确认: 'confirm', 正在调整: 'adjust', 正在停下来: 'stop', 正在写东西: 'write',
  正在看屏幕: 'scan', 正在安排后台: 'route',
} as const satisfies Record<WorkPhrase, string>
