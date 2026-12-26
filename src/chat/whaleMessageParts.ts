import type { WhaleNativeChatStep } from '../platform/types'
import { visibleStepLabel } from './workingStatus'

/** 一轮回复里可单独渲染、单独持久化的片段。旧消息只有 text，读出时迁移成 parts。 */
export type WhaleMsgPart =
  | { kind: 'ack'; text: string }
  | { kind: 'progress'; text: string; level: 'result' | 'blocker' | 'plan' }
  | { kind: 'text'; text: string }
  | { kind: 'card'; card: Record<string, unknown> }
  | { kind: 'attachment'; fileName: string; mime: string; previewUrl?: string }
  | { kind: 'page'; pageId: string; title: string; summary: string }
  | { kind: 'task'; taskId: string }
  | { kind: 'final'; text: string; unverified?: string[] }

export interface WhaleReaction {
  by: 'user' | 'assistant'
  emoji: string
}

export interface WhaleChatMessage {
  id: string
  role: 'user' | 'assistant'
  text: string
  turnId?: string
  parts?: WhaleMsgPart[]
  reactions?: WhaleReaction[]
  steps?: WhaleNativeChatStep[]
  model?: string
  elapsedMs?: number
  compressionRatio?: number
  savedChars?: number
  cacheHitRatio?: number
  /** 模型原始输出。回放历史用它，不用界面上拼出来的 ack / 进度 / 摘要。 */
  modelText?: string
  /** 发送给模型的完整原文（含已上传文档路径头），用于重试/重新生成时不丢失附件路径。 */
  submitText?: string
  variants?: WhaleChatMessage[]
  delivery?: "sending" | "queued" | "cancelled" | "unknown" | "failed"
  favorite?: boolean
  files?: Array<{ fileName: string; absolutePath: string; bytes: number }>
  prompt?: string
  /** 本地确认或插话，没有进过模型上下文。 */
  local?: boolean
  /** Occurrence reference from a local reminder. Always re-read the schedule before editing. */
  reminderKey?: string
  /** 这一轮相对上一轮不是纯追加（首轮或压缩后）。 */
  prefixFresh?: boolean
  reasoning?: string
  reasoningMs?: number
  error?: boolean
  suggestions?: string[]
  steered?: boolean
  images?: string[]
  createdAt?: number
}

export interface WhaleChatEvent {
  type: string
  text?: string
  level?: string
  approvalId?: string
  tool?: string
  summary?: string
  taskId?: string
  state?: string
}

export interface ApprovalResolveResult {
  ok?: boolean
  status?: string
  executed?: boolean
  already?: boolean
}

/** 批准卡只在 pending 时可以点。其余状态都是终态，文案不能暗示这次点击还在推动任务。 */
export function approvalCardCopy(state: string): { actionable: boolean; detail: string } {
  switch (state) {
    case 'pending':
      return { actionable: true, detail: '' }
    case 'accepted':
      return { actionable: false, detail: '已批准，正在执行。' }
    case 'failed':
      return { actionable: false, detail: '操作未能完成，请核对结果。' }
    case 'declined':
      return { actionable: false, detail: '已取消这次操作。' }
    case 'cancelled':
      return { actionable: false, detail: '任务已停止，这次确认不再执行。' }
    case 'expired':
      return { actionable: false, detail: '这条确认已过期，没有执行。' }
    case 'already':
      return { actionable: false, detail: '已经确认过了，没有再次执行。' }
    default:
      return { actionable: false, detail: '任务已经结束，这次点击没有再执行。' }
  }
}

export function approvalStateFromResult(accept: boolean, res: ApprovalResolveResult | null | undefined): string {
  if (!res || typeof res !== 'object') return 'pending'
  if (res.ok === false && res.status === 'accepted') return 'failed'
  if (res.already === true || res.status === 'already') return 'already'
  if (typeof res.status === 'string' && res.status) return res.status
  if (res.executed === true) return 'accepted'
  if (res.ok === true && !accept) return 'declined'
  return 'stale'
}

export function applyApprovalStates(
  parts: WhaleMsgPart[],
  updates: Array<{ id?: string; state?: string }>,
): WhaleMsgPart[] {
  if (!updates.length) return parts
  const byId = new Map<string, string>()
  updates.forEach(item => {
    const id = (item.id || '').trim()
    const state = (item.state || '').trim()
    if (id && state) byId.set(id, state)
  })
  if (byId.size === 0) return parts
  return parts.map(part => {
    if (part.kind !== 'card' || part.card.type !== 'approval') return part
    const id = typeof part.card.approvalId === 'string' ? part.card.approvalId : ''
    const state = byId.get(id)
    if (!state || part.card.resultNote || (state === 'pending' && part.card.state && part.card.state !== 'pending')) return part
    return { ...part, card: { ...part.card, state } }
  })
}

export function approvalOnly(parts: WhaleMsgPart[] | undefined) {
  return !!parts?.some(p => p.kind === 'card' && p.card.type === 'approval') &&
    parts.every(p => p.kind === 'progress' || (p.kind === 'card' && p.card.type === 'approval'))
}

export function hasApproval(parts: WhaleMsgPart[] | undefined, id: string) {
  return !!parts?.some(p => p.kind === 'card' && p.card.type === 'approval' && p.card.approvalId === id)
}

export function recordApproval(parts: WhaleMsgPart[], id: string, state: string, note: string): WhaleMsgPart[] {
  if (!hasApproval(parts, id)) return parts
  return parts.map(part => {
    if (part.kind !== 'card' || part.card.type !== 'approval' || part.card.approvalId !== id) return part
    // A delayed second tap or a failed bridge response cannot replace a known receipt.
    if (part.card.resultNote || (part.card.state !== 'pending' && state === 'pending')) return part
    return { ...part, card: { ...part.card, state, ...(note ? { resultNote: note } : {}) } }
  })
}

export const REPORT_PAGE_CHARS = 900
const MAX_PROGRESS = 6

export function messagePlainText(parts: WhaleMsgPart[]): string {
  return parts
    .map(part => {
      if (part.kind === 'ack' || part.kind === 'text' || part.kind === 'final') return part.text.trim()
      if (part.kind === 'page') return part.summary.trim()
      return ''
    })
    .filter(Boolean)
    .join('\n\n')
}

function isPart(value: unknown): value is WhaleMsgPart {
  if (!value || typeof value !== 'object') return false
  const kind = (value as { kind?: unknown }).kind
  if (kind === 'ack' || kind === 'text' || kind === 'final') {
    return typeof (value as { text?: unknown }).text === 'string'
  }
  if (kind === 'progress') {
    const level = (value as { level?: unknown }).level
    return typeof (value as { text?: unknown }).text === 'string' &&
      (level === 'result' || level === 'blocker' || level === 'plan')
  }
  if (kind === 'card') return typeof (value as { card?: unknown }).card === 'object' && (value as { card?: unknown }).card !== null
  if (kind === 'attachment') return typeof (value as { fileName?: unknown }).fileName === 'string'
  if (kind === 'page') {
    const page = value as { pageId?: unknown; title?: unknown; summary?: unknown }
    return typeof page.pageId === 'string' && typeof page.title === 'string' && typeof page.summary === 'string'
  }
  if (kind === 'task') return typeof (value as { taskId?: unknown }).taskId === 'string'
  return false
}

/** 把只存了 text 的旧消息补成 parts，已有 parts 的消息原样保留。 */
export function migrateStoredMessage(raw: unknown): WhaleChatMessage | null {
  if (!raw || typeof raw !== 'object') return null
  const row = raw as Record<string, unknown>
  const role = row.role === 'user' || row.role === 'assistant' ? row.role : null
  const id = typeof row.id === 'string' && row.id ? row.id : ''
  if (!role || !id) return null
  const text = typeof row.text === 'string' ? row.text : ''
  const storedParts = Array.isArray(row.parts) ? row.parts.filter(isPart) : []
  const parts = storedParts.length > 0
    ? storedParts
    : (text.trim()
      ? [{ kind: role === 'assistant' ? 'final' as const : 'text' as const, text }]
      : [])
  const reactions: WhaleReaction[] | undefined = Array.isArray(row.reactions)
    ? row.reactions.flatMap((item): WhaleReaction[] => {
      if (!item || typeof item !== 'object') return []
      const by = (item as { by?: unknown }).by
      const emoji = (item as { emoji?: unknown }).emoji
      if ((by === 'user' || by === 'assistant') && typeof emoji === 'string' && emoji) {
        return [{ by, emoji }]
      }
      return []
    })
    : undefined
  const modelText = typeof row.modelText === 'string' && row.modelText ? row.modelText : undefined
  return {
    ...(row as unknown as WhaleChatMessage),
    id,
    role,
    text: text || messagePlainText(parts),
    turnId: typeof row.turnId === 'string' && row.turnId ? row.turnId : id,
    parts,
    reactions,
    reasoning: undefined,
    reasoningMs: undefined,
    modelText,
    local: row.local === true || row.model === 'coordinator' || row.model === 'side-lane-fast' ? true : undefined,
    prefixFresh: row.prefixFresh === true ? true : undefined,
  }
}

export const NATIVE_HISTORY_LIMIT = 40

export interface NativeHistoryItem {
  role: 'user' | 'assistant'
  text: string
  modelText?: string
  local?: boolean
}

/** 回放给原生的历史。连续轮次可以不带正文，由会话转录自己追加。 */
export function buildNativeHistoryRequest(
  prior: Array<Pick<WhaleChatMessage, 'role' | 'text' | 'modelText' | 'local' | 'steered' | 'turnId' | 'id'>>,
  previousClientTurnIndex: number | null,
): {
  history?: NativeHistoryItem[]
  clientTurnIndex: number
  lastAssistantTurnId?: string
  sendHistory: boolean
} {
  const countable = prior.filter(message => !message.local && !message.steered)
  const countedTurns = countable.filter(message => message.role === 'user').length + 1
  // 界面只保留最近几十条，按可见消息重数会卡住，引擎就会用界面文字重写转录。
  // 已知上一轮序号时始终 +1，窗口滑走也不把前缀打断。
  const clientTurnIndex = previousClientTurnIndex != null ? previousClientTurnIndex + 1 : countedTurns
  let lastAssistantTurnId: string | undefined
  for (let index = countable.length - 1; index >= 0; index -= 1) {
    if (countable[index].role !== 'assistant') continue
    lastAssistantTurnId = countable[index].turnId || countable[index].id
    break
  }
  const continuous = previousClientTurnIndex != null && clientTurnIndex === previousClientTurnIndex + 1
  if (continuous) {
    return { clientTurnIndex, lastAssistantTurnId, sendHistory: false }
  }
  const history = countable.slice(-NATIVE_HISTORY_LIMIT).flatMap((message): NativeHistoryItem[] => {
    const text = (message.modelText ?? message.text ?? '').trim()
    if (!text) return []
    return [{
      role: message.role,
      text,
      ...(message.modelText ? { modelText: message.modelText } : {}),
    }]
  })
  return { history, clientTurnIndex, lastAssistantTurnId, sendHistory: true }
}

export function applyChatEvent(parts: WhaleMsgPart[], event: WhaleChatEvent): WhaleMsgPart[] {
  const text = (event.text || '').trim()
  if (event.type === 'ack') {
    if (!text || parts.some(part => part.kind === 'ack')) return parts
    return [...parts, { kind: 'ack', text: text.slice(0, 40) }]
  }
  if (event.type === 'interim') {
    if (!text) return parts
    return [...parts, { kind: 'text', text }]
  }
  if (event.type === 'progress') {
    if (!text) return parts
    const level = event.level === 'blocker' || event.level === 'plan' || event.level === 'result'
      ? event.level
      : 'result'
    const label = visibleStepLabel(text).slice(0, 80)
    const next = parts.filter(part => !(part.kind === 'progress' && part.level === level && part.text === label))
    next.push({ kind: 'progress', text: label, level })
    const progress = next.filter(part => part.kind === 'progress')
    if (progress.length <= MAX_PROGRESS) return next
    const drop = progress.length - MAX_PROGRESS
    let skipped = 0
    return next.filter(part => {
      if (part.kind !== 'progress') return true
      skipped += 1
      return skipped > drop
    })
  }
  if (event.type === 'approval') {
    const approvalId = (event.approvalId || '').trim()
    const tool = (event.tool || '').trim()
    const nextState = (event.state || '').trim()
    const existing = parts.findIndex(part => part.kind === 'card' && part.card.approvalId === approvalId)
    if (existing >= 0) {
      if (!nextState || nextState === 'pending') return parts
      const current = parts[existing]
      if (current.kind !== 'card' || current.card.resultNote) return parts
      const copy = parts.slice()
      copy[existing] = { ...current, card: { ...current.card, state: nextState } }
      return copy
    }
    if (!approvalId || !tool) return parts
    return [...parts, {
      kind: 'card',
      card: {
        type: 'approval',
        approvalId,
        tool,
        summary: (event.summary || '这项操作要等你点头才会执行。').slice(0, 160),
        state: nextState || 'pending',
      },
    }]
  }
  if (event.type === 'task_update' && event.taskId) {
    if (parts.some(part => part.kind === 'task' && part.taskId === event.taskId)) return parts
    return [...parts, { kind: 'task', taskId: event.taskId }]
  }
  return parts
}

/** 终稿到来时保留已落下的开工确认和中途文字，不用最后一轮覆盖它们。 */
export function finalizeTurn(liveParts: WhaleMsgPart[], reply: string, steps: WhaleNativeChatStep[] = [], pageId = ''): WhaleMsgPart[] {
  const kept = liveParts.filter(part => part.kind !== 'final')
  const clean = reply.trim()
  if (kept.some(part => part.kind === 'card' && part.card.type === 'approval') &&
    ['等待你确认。', 'Waiting for your confirmation.', '已准备好，等你确认后再继续。', '前面的步骤先做到这里。下面这项要等你确认才会执行。'].includes(clean)) {
    return [...kept, ...partsFromSteps(steps)]
  }
  const extras = partsFromSteps(steps)
  const unverified = unverifiedLines(clean)
  const report = maybeReportPage(clean, pageId || `page-${kept.length}`)
  const spoken = report.summary
  const bubbles = splitBubbles(spoken)
  const finals: WhaleMsgPart[] = bubbles.map((bubble, index) => (
    index === bubbles.length - 1
      ? { kind: 'final', text: bubble, unverified: unverified.length ? unverified : undefined }
      : { kind: 'text', text: bubble }
  ))
  const page = report.page
    ? [{ kind: 'page' as const, pageId: report.page.pageId, title: report.page.title, summary: report.page.summary }]
    : []
  return [...kept, ...extras, ...finals, ...page]
}

export function maybeReportPage(text: string, pageId: string): {
  summary: string
  page?: { pageId: string; title: string; summary: string; body: string }
} {
  const clean = text.trim()
  if (clean.length < REPORT_PAGE_CHARS) return { summary: clean }
  const summary = `${clean.slice(0, 180).trim()}…`
  return {
    summary: `${summary}\n\n完整内容在报告页里。`,
    page: { pageId, title: '完整回复', summary, body: clean },
  }
}

export function splitBubbles(text: string): string[] {
  const trimmed = text.trim()
  if (!trimmed) return []
  if (trimmed.includes('```') || trimmed.length > 700) return [trimmed]
  const parts = trimmed.split(/\n{2,}/).map(part => part.trim()).filter(Boolean)
  if (parts.length < 2 || parts.length > 4) return [trimmed]
  return parts
}

function unverifiedLines(text: string): string[] {
  return text
    .split(/\n+/)
    .map(line => line.trim())
    .filter(line => line.includes('未验证') || line.includes('没验证'))
    .slice(0, 4)
}

export function partsFromSteps(steps: WhaleNativeChatStep[]): WhaleMsgPart[] {
  const out: WhaleMsgPart[] = []
  const seen = new Set<string>()
  for (const step of steps) {
    if (!step.ok) continue
    if ((step.tool === 'whale_file_export' || step.tool === 'whale_html_to_pdf') && step.label) {
      const extracted = step.label.split(/[：:]/).slice(1).join(':').trim()
      const fileName = extracted || (step.tool === 'whale_html_to_pdf' ? 'document.pdf' : '')
      if (fileName && !seen.has(fileName)) {
        seen.add(fileName)
        out.push({
          kind: 'attachment',
          fileName,
          mime: fileName.toLowerCase().endsWith('.pdf') ? 'application/pdf' : 'application/octet-stream',
        })
      }
    }
    const taskId = step.detail?.trim()
    if (taskId && (step.tool === 'whale_execution_router' || step.label.includes('转后台')) && !seen.has(taskId)) {
      seen.add(taskId)
      out.push({ kind: 'task', taskId })
    }
  }
  return out
}

export function peelStreamedInterim(streaming: string, interim: string): string {
  const needle = interim.trim()
  if (!needle) return streaming
  const idx = streaming.lastIndexOf(needle)
  if (idx < 0) return streaming
  return `${streaming.slice(0, idx)}${streaming.slice(idx + needle.length)}`.replace(/^\n+/, '')
}

const CHOICE_RE = /([\u4e00-\u9fa5A-Za-z0-9]{2,8})还是([\u4e00-\u9fa5A-Za-z0-9]{2,8})/

/** 模型给了胶囊就用；否则只在明确二选一或要不要时补，不给每条回复塞通用尾巴。 */
export function chipsOnDemand(parsed: string[] | undefined, reply: string): string[] {
  const explicit = (parsed ?? []).map(item => item.trim()).filter(Boolean).slice(0, 4)
  if (explicit.length > 0) return explicit
  const tail = reply.trim().slice(-160)
  if (!tail) return []
  const choice = CHOICE_RE.exec(tail)
  if (choice) {
    const rawA = choice[1].trim()
    const a = rawA.replace(/^(?:你还没说|还没说|你是想|你想|你要|你打算|打算|准备|需要|应该|请问|先|是|选|要)/, '') || rawA
    const b = choice[2].trim()
    if (a && b && a !== b) return [a, b, '先不急']
  }
  if (['要不要', '试试', '需要吗', '好不好', '是否'].some(token => tail.includes(token))) {
    return ['好呀，直接做', '先不用了', '我有补充']
  }
  if (['权限弹窗', '亲手点', '登录', '验证码', '授权后'].some(token => tail.includes(token))) {
    return ['▶ 已处理，继续', '换个方式', '先停这里']
  }
  return []
}

export function friendlyError(raw: string): { text: string; retry: boolean; openModels: boolean } {
  const source = raw.trim()
  if (!source) return { text: '刚才没连上，再试一次就好。', retry: true, openModels: false }
  if (/API Key|模型与密钥|未配置可用模型/.test(source)) {
    return { text: '还没配好模型密钥。去「我的 → 模型与密钥」填一下，我就能继续。', retry: false, openModels: true }
  }
  if (/timeout|超时|429|网络|ENOTFOUND|Failed to fetch|ECONN/i.test(source)) {
    return { text: '网络有点慢，我这边没收到完整回复。可以再发一次。', retry: true, openModels: false }
  }
  if (/取消|cancel/i.test(source)) {
    return { text: '已停下来了。', retry: false, openModels: false }
  }
  if (source.length <= 80 && !/Exception|error:|\.kt:|\.java:|at /i.test(source)) {
    return { text: source, retry: !source.includes('停'), openModels: source.includes('模型与密钥') }
  }
  return { text: '这一步没做成。你可以再试一次，或者换种说法告诉我。', retry: true, openModels: false }
}

/** 纯确认短句本地回一个表情，不再打一轮模型。 */
export function localConfirmation(text: string): { emoji: string; reply: string } | null {
  const value = text.trim()
  if (!value || value.length > 8) return null
  if (/^(好的|好呀|好啊|谢谢|感谢|嗯|嗯嗯|ok|okay|收到|知道了)$/i.test(value)) {
    return { emoji: /谢/.test(value) ? '💛' : '👍', reply: '收到' }
  }
  return null
}

export function shouldResumeWithoutUserMessage(ageMs: number, live: boolean, maxAgeMs = 7_200_000): boolean {
  return !live && ageMs >= 0 && ageMs <= maxAgeMs
}

export function slowToolHandoffMs(): number {
  return 25_000
}

export const SLOW_HANDOFF_TOOLS = [
  'whale_web_fetch',
  'whale_mcp_call',
  'whale_web_search',
  'whale_web_render',
  'whale_code_run',
  'whale_image_search',
  'whale_html_to_pdf',
  'whale_knowledge_read',
  'whale_remote_exec',
  'whale_remote_mcp',
] as const

export function shouldHandoffSlowTool(tool: string, isWorker: boolean): boolean {
  return !isWorker && (SLOW_HANDOFF_TOOLS as readonly string[]).includes(tool)
}
