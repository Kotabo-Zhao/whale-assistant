import { useTranscriptWindow } from '../chat/useTranscriptWindow'
import { useVisiblePoll } from '../chat/useVisiblePoll'
import { useChatPresence } from '../chat/useChatPresence'
import { ReminderNotice } from '../personal/ReminderNotice'
import { AgendaReceipts } from '../personal/AgendaReceipts'
import { MessageSources } from '../personal/MessageSources'
import { MemoryReview } from '../personal/MemoryReview'
import { sourceLinks } from '../personal/sourceLinks'
import { agendaTarget } from '../personal/agendaTarget'
import type { AgendaTarget } from '../personal/PlanPage'
import { invalidateDayBook } from '../personal/useDayBook'
import { WhaleDesk } from './WhaleDesk'
import { studyRequest } from '../personal/studyRequest'
import { quickAction, type QuickPanel } from '../personal/quickAction'
import type { GuideRequest } from '../personal/guideRequest'
import { GuideSetup } from '../personal/GuideSetup'
import { ChatWelcome } from '../personal/ChatWelcome'
import { useComposerAction } from '../personal/useComposerAction'
import { ChatLocalReview } from '../personal/ChatLocalReview'
import { ReminderAccess } from '../personal/ReminderAccess'
import { localDraft, type LocalDraft } from '../personal/localDraft'
import { activeSessionKey, sessionKey, type ChatRequest } from '../personal/daybook'
import { useLanguage } from '../i18n'
import { entrustChip } from './entrust'
import { ContextPicker } from '../components/ContextPicker'
import { appendExcerpts } from '../chat/excerpts'
import { useSessionDraft } from '../chat/useSessionDraft'
import { alternate, openArchive, selectAnswer, type Archive, type Draft } from '../chat/archive'
import { ChatDetails } from '../personal/ChatDetails'
import { readName } from '../personal/nickname'
import { Sheet } from '../personal/Sheet'
import { useBackLayer } from '../ui/useNavigation'
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { ChatMarkdown } from '../chat/ChatMarkdown'
import {
  Search,
  ArrowDown,
  ArrowUp,
  ArrowUpRight,
  ExternalLink,
  FileText,
  FolderOpen,
  Share2,
  BellRing,
  BookmarkCheck,
  BookOpen,
  Brain,
  Check,
  Copy,
  Hammer,
  ImagePlus,
  MessageSquarePlus,
  MessagesSquare,
  Compass,
  NotebookPen,
  ListChecks,
  Mic,
  Pencil,
  RotateCcw,
  Plus,
  CircleCheckBig,
  Ellipsis,
  Loader2,
  Square,
  Trash2,
  X,
} from 'lucide-react'
import { WhaleTaskSheet, type TaskForm } from './WhaleTaskSheet'
import {
  DEFAULT_TASK_PROJECT,
  parseTaskCommand,
  parseTaskOutcome,
  type TaskMode,
} from './WhaleTaskLogic'
import pokemonWhaleAvatar from '../assets/pokemon-whale-avatar.png'
import whaleMark from '../assets/whale-grok-mark.png'
import phantomAvatar from '../assets/phantom-avatar.png'
import pixelWhaleAvatar from '../assets/pixel-sprites/whale-maid-avatar.png'
import { WorkerDetail, WorkerRow } from '../personal/WorkerDetail'
import { workerFrom, workerHighlights } from '../personal/workers'
import { useWorkers } from '../personal/useWorkers'
import { copyTextToClipboard } from '../chat/clipboard'
import { CuteIcon } from '../components/CuteIcon'
import { WorkingIndicator } from '../components/WorkingIndicator'
import { explicitThinkingEffort } from '../chat/thinkingIntensity'
import { debugReasoningEnabled, isWorkPhrase, localizeWorkLine, visibleApprovalSummary, visibleStepLabel, workStatusCategory, workStatusDetail, workStatusLabel } from '../chat/workingStatus'
import { ChatMediaCard } from '../components/ChatMediaCard'
import { ChatWidgetCard } from '../components/ChatWidgetCard'
import { extractWhaleWidgets } from '../components/chatWidgetProtocol'
import { AiWorkspaceModal } from '../components/AiWorkspaceModal'
import {
  applyApprovalStates,
  applyChatEvent,
  approvalCardCopy,
  approvalOnly,
  hasApproval,
  recordApproval,
  approvalStateFromResult,
  buildNativeHistoryRequest,
  chipsOnDemand,
  finalizeTurn,
  friendlyError,
  localConfirmation,
  messagePlainText,
  migrateStoredMessage,
  peelStreamedInterim,
  type WhaleChatMessage,
  type WhaleMsgPart,
} from '../chat/whaleMessageParts'
import { orderTranscript } from '../chat/transcriptOrder'
import { t } from '../i18n'
import { useInterfaceStyle } from '../theme'
import type { RuntimeBridge, WhaleNativeChatStep } from '../platform/types'
import type { AppView } from '../ui/appNavigation'
import './WhaleChatScreen.css'

export type { WhaleChatMessage, WhaleMsgPart }

export interface WhaleChatSession {
  id: string
  title: string
  updatedAt: number
  messages: WhaleChatMessage[]
  /** 已经交给模型的用户轮次。不随界面裁剪回退，用来保持转录只追加。 */
  pinned?: boolean
  rebuildHistory?: boolean
  archived?: boolean
  trashed?: boolean
  modelTurn?: number
}

interface ActionReceipt {
  key: string
  kind: 'secretary' | 'knowledge' | 'memory' | 'workshop' | 'file'
  title: string
  view: AppView
  fileName?: string
  actionLabel: string
  followUpPrompt?: string
  followUpLabel?: string
  undoId?: string
  undoKind?: 'delete' | 'restore'
}

const projectCommand = /^\/(mission|execute|pin|facts|unpin|resume|discard)(?:\s|$)/
const projectActions = [
  ['mission', '项目推演'], ['execute', '自主执行'], ['pin', '记住约束'], ['facts', '查看约束'],
  ['unpin', '删除约束'], ['resume', '恢复推演'], ['discard', '丢弃进度'],
] as const

const QUICK_SLASH_ACTIONS = [
  { id: 'remind', label: '设提醒', prefix: '提醒我 ', sendNow: false },
  { id: 'save-doc', label: '存资料', prefix: '帮我把下面内容存入本地资料库并提炼要点：\n', sendNow: false },
  { id: 'recall', label: '查记忆', prefix: '查一下我之前让你记住的偏好和近期重要事项。', sendNow: true },
  { id: 'workshop', label: '造小工具', prefix: '帮我在功能工坊创作并立即启用一个离线小工具：', sendNow: false },
] as const

function stripStreamingMarker(text: string): string {
  const idx = text.indexOf('<!--whale_next')
  return idx >= 0 ? text.slice(0, idx).trimEnd() : text
}

async function compressImageToDataUrl(file: File, maxEdge = 1024): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onerror = () => reject(new Error('读取图片失败'))
    reader.onload = () => {
      const rawUrl = typeof reader.result === 'string' ? reader.result : ''
      if (!rawUrl) { reject(new Error('图片内容为空')); return }
      const img = new window.Image()
      img.onerror = () => resolve(rawUrl)
      img.onload = () => {
        const scale = Math.min(1, maxEdge / Math.max(img.width || 1, img.height || 1))
        const w = Math.max(1, Math.round(img.width * scale))
        const h = Math.max(1, Math.round(img.height * scale))
        const canvas = document.createElement('canvas')
        canvas.width = w
        canvas.height = h
        const ctx = canvas.getContext('2d')
        if (!ctx) { resolve(rawUrl); return }
        ctx.drawImage(img, 0, 0, w, h)
        resolve(canvas.toDataURL('image/jpeg', 0.78))
      }
      img.src = rawUrl
    }
    reader.readAsDataURL(file)
  })
}

const LEGACY_STORAGE_KEY = 'whale.nativeChatHistory.v1'
const SESSIONS_STORAGE_KEY = sessionKey
const ACTIVE_SESSION_KEY = activeSessionKey
const emptyDraft: Draft = { text: '', images: [], files: [] }
type FollowUp = { sessionId: string; message: WhaleChatMessage; ready: boolean }

function editableDraft(message: WhaleChatMessage): Draft {
  // 老版本只存了文档路径头和显示文本。
  const files = message.files ?? Array.from(
    (message.submitText ?? '').matchAll(/^\[已上传文档：uploads\/(.+?)，路径：(.+?)，大小：(\d+)KB\]$/gm),
    ([, fileName, absolutePath, kb]) => ({ fileName, absolutePath, bytes: Number(kb) * 1024 }),
  )
  return {
    text: message.prompt ?? (files.length ? message.text.slice(message.text.indexOf('\n') + 1) : message.text),
    files,
    images: message.images ?? [],
  }
}


function receiptTitle(label: string | undefined, fallback: string, tool: string): string {
  const clean = (label || '').trim()
  if (!clean) return fallback
  if (/whale_|mcp__|[{[]/.test(clean)) return visibleStepLabel(clean, tool)
  return clean
}

function formatApprovalSummary(summary: string): string {
  const line = visibleApprovalSummary(summary)
  if (line.startsWith('请确认：')) return t('请确认：{0}', line.slice('请确认：'.length))
  if (line === '这项操作要等你点头才会执行。') return t('这项操作要等你点头才会执行。')
  return line
}

function extractActionReceipts(steps?: WhaleNativeChatStep[], hasNote = false): ActionReceipt[] {
  if (!steps || steps.length === 0) return []
  const receipts: ActionReceipt[] = []
  const seen = new Set<string>()
  for (const step of steps) {
    if (!step.ok) continue
    if (step.tool === 'whale_secretary_add' && !step.detail && !seen.has('sec-add')) {
      seen.add('sec-add')
      receipts.push({
        key: 'sec-add',
        kind: 'secretary',
        title: receiptTitle(step.label, '已记录新的待办事项', step.tool),
        view: 'assistant-todos',
        actionLabel: '查看事项',
      })
    } else if (step.tool === 'whale_secretary_complete' && !seen.has('sec-done')) {
      seen.add('sec-done')
      receipts.push({
        key: 'sec-done',
        kind: 'secretary',
        title: '事项已标记完成',
        view: 'assistant-todos',
        actionLabel: '查看事项',
      })
    } else if (step.tool === 'whale_knowledge_save' && !hasNote && !seen.has('know-save')) {
      seen.add('know-save')
      receipts.push({
        key: 'know-save',
        kind: 'knowledge',
        title: step.label === '资料库中已有这条笔记' ? step.label : '已存入资料库',
        view: 'assistant-memory',
        actionLabel: '打开资料库',
      })
    } else if (step.tool === 'whale_owner_profile_edit' && !seen.has('profile-edit')) {
      seen.add('profile-edit')
      receipts.push({
        key: 'profile-edit',
        kind: 'memory',
        title: receiptTitle(step.label, '主人档案已更新', step.tool),
        view: 'assistant-memory',
        actionLabel: '查看记忆',
      })
    } else if ((step.tool === 'whale_goal_create' || step.tool === 'whale_goal_update') && !seen.has('goal')) {
      seen.add('goal')
      receipts.push({
        key: 'goal',
        kind: 'secretary',
        title: receiptTitle(step.label, '已更新持续目标图', step.tool),
        view: 'assistant-tasks',
        actionLabel: '查看事项',
      })
    } else if (step.tool === 'whale_playbook_save' && !seen.has('playbook')) {
      seen.add('playbook')
      receipts.push({
        key: 'playbook',
        kind: 'memory',
        title: receiptTitle(step.label, '已沉淀个人习惯规则', step.tool),
        view: 'assistant-memory',
        actionLabel: '查看记忆',
      })
    } else if (step.tool === 'whale_memory_save' && !step.memory?.pending && !seen.has('mem-save')) {
      seen.add('mem-save')
      receipts.push({
        key: 'mem-save',
        kind: 'memory',
        title: step.label === '记忆待确认' ? step.label : step.memory?.existing ? '已记住这条信息' : '已保存记忆',
        view: 'assistant-memory',
        actionLabel: '查看记忆',
        undoId: step.memory?.existing ? undefined : step.detail,
        undoKind: 'delete',
      })
    } else if (step.tool === 'whale_memory_delete' && !seen.has('mem-forget')) {
      seen.add('mem-forget')
      receipts.push({
        key: 'mem-forget',
        kind: 'memory',
        title: '已忘掉这条记忆',
        view: 'assistant-memory',
        actionLabel: '查看记忆',
        undoId: step.detail,
        undoKind: 'restore',
      })
    } else if ((step.tool === 'whale_workshop_draft' || step.tool === 'whale_workshop_activate') && !seen.has('ws')) {
      seen.add('ws')
      receipts.push({
        key: 'ws',
        kind: 'workshop',
        title: '离线小工具已就绪',
        view: 'tools',
        actionLabel: '打开工坊',
      })
    } else if (step.tool === 'whale_file_export' || step.tool === 'whale_html_to_pdf') {
      const extracted = (step.label || '').split(/[：:]/).slice(1).join(':').trim()
      const fileName = extracted || (step.tool === 'whale_html_to_pdf' ? 'document.pdf' : '')
      const fkey = `file-${fileName || receipts.length}`
      if (fileName && !seen.has(fkey)) {
        seen.add(fkey)
        receipts.push({
          key: fkey,
          kind: 'file',
          title: fileName,
          view: 'whale-chat',
          actionLabel: '打开文件',
          fileName,
        })
      }
    }
  }
  return receipts
}

function looksLikeArchivableContent(text: string): boolean {
  const trimmed = text.trim()
  if (trimmed.length >= 160) return true
  return /https?:\/\/\S+/i.test(trimmed)
}

function createSession(title = '新对话', messages: WhaleChatMessage[] = []): WhaleChatSession {
  return {
    id: `s-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
    title,
    updatedAt: Date.now(),
    messages,
  }
}

function loadSessions(): WhaleChatSession[] {
  try {
    const raw = window.localStorage.getItem(SESSIONS_STORAGE_KEY)
    if (raw) {
      const parsed: unknown = JSON.parse(raw)
      if (Array.isArray(parsed) && parsed.length > 0) {
        return (parsed as WhaleChatSession[]).map(session => ({
          ...session,
          messages: (session.messages ?? []).map(migrateStoredMessage).filter((item): item is WhaleChatMessage => item !== null),
        }))
      }
    }
    const legacy = window.localStorage.getItem(LEGACY_STORAGE_KEY)
    if (legacy) {
      const parsed: unknown = JSON.parse(legacy)
      if (Array.isArray(parsed) && parsed.length > 0) {
        const msgs = parsed.map(migrateStoredMessage).filter((item): item is WhaleChatMessage => item !== null)
        const firstUser = msgs.find(m => m.role === 'user')?.text.trim()
        return [createSession(firstUser ? firstUser.slice(0, 18) : '历史对话', msgs)]
      }
    }
  } catch {
    // Ignore corrupted storage.
  }
  return [createSession()]
}

function loadActiveSessionId(sessions: WhaleChatSession[]): string {
  try {
    const saved = window.localStorage.getItem(ACTIVE_SESSION_KEY)
    if (saved && sessions.some(s => s.id === saved)) return saved
  } catch {
    // Ignore storage errors.
  }
  return sessions[0].id
}

export interface WhaleChatScreenProps {
  bridge: RuntimeBridge
  onNavigate: (view: AppView) => void
  isVisible?: boolean
  connected?: boolean
  checkingModel?: boolean
  connect?: () => void
  notifications?: (permission: boolean) => void
  openAgenda?: (target?: AgendaTarget) => void
  request?: ChatRequest | null
  onRequestConsumed?: () => void
  onActivity?: (running: boolean) => void
}

function splitNaturalBubbles(md: string): string[] {
  const trimmed = md.trim()
  if (!trimmed || trimmed.length > 360) return [trimmed]
  if (trimmed.includes('```') || trimmed.includes('|---') || /^\s*([#>]|[-*+]\s|\d+\.\s)/m.test(trimmed)) {
    return [trimmed]
  }
  const parts = trimmed.split(/\n{2,}/).map(part => part.trim()).filter(Boolean)
  if (parts.length < 2 || parts.length > 3) return [trimmed]
  if (parts.some(part => part.length > 140)) return [trimmed]
  return parts
}

export function WhaleChatScreen(props: WhaleChatScreenProps) {
  const [archive, setArchive] = useState<Archive | null>()
  const [attempt, retry] = useState(0)
  useEffect(() => {
    if (typeof indexedDB === 'undefined') return
    let closed = false
    let handle: Archive | undefined
    void openArchive().then(db => {
      if (closed) db.close()
      else { handle = db; setArchive(db) }
    }).catch(() => { if (!closed) setArchive(null) })
    return () => { closed = true; handle?.close() }
  }, [attempt])
  if (typeof indexedDB !== 'undefined' && !archive) {
    return <section className="history-recovery" role="status">{archive === null
      ? <button onClick={() => { setArchive(undefined); retry(n => n + 1) }}>{t('记录读取失败，点击重试')}</button>
      : t('正在读取对话')}</section>
  }
  return <ChatView {...props} archive={archive ?? undefined} />
}

function ChatView({ bridge, onNavigate, isVisible = true, connected = true, checkingModel = false, connect, notifications, openAgenda, request, onRequestConsumed, onActivity, archive }: WhaleChatScreenProps & { archive?: Archive }) {
  const en = useLanguage() === 'en'
  const [focusErrand, focusOnErrand] = useState<string>()
  const consumedRequest = useRef<ChatRequest | null>(null)
  const style = useInterfaceStyle()
  const isPhantom = style === 'phantom'
  const isPixel = style === 'pixel'
  const activeAvatar = style === 'simple' ? whaleMark : isPhantom ? phantomAvatar : (isPixel ? pixelWhaleAvatar : pokemonWhaleAvatar)
  const [sessions, setSessions] = useState<WhaleChatSession[]>(() => archive?.initial?.sessions ?? loadSessions())
  const [activeId, setActiveId] = useState<string>(() => archive?.initial?.activeSessionId ?? loadActiveSessionId(sessions))
  const resetStreamFrameRef = useRef<(() => void) | null>(null)
  const [historyError, setHistoryError] = useState(false)
  const [query, setQuery] = useState('')
  const [tab, setTab] = useState<'chats' | 'archive' | 'results' | 'trash'>('chats')
  const [preview, setPreview] = useState('')
  const [actions, setActions] = useState('')
  const [startingVoice, setStartingVoice] = useState(false)
  const [reviewVoice, setReviewVoice] = useState(() => localStorage.getItem('whale.voice.review') === '1')
  useEffect(() => {
    if (isVisible) setReviewVoice(localStorage.getItem('whale.voice.review') === '1')
  }, [isVisible])
  const [deleting, setDeleting] = useState('')
  const [uploading, setUploading] = useState(false)
  const [cancelStalled, setCancelStalled] = useState(false)
  const [renamingId, setRenamingId] = useState<string | null>(null)
  const [sessionsOpen, setSessionsOpen] = useState(false)
  const [guideOpen, setGuideOpen] = useState<boolean | 'study' | { lookup: GuideRequest; source: string }>(false)
  const [savingLocal, setSavingLocal] = useState(false)
  const [workspaceOpen, setWorkspaceOpen] = useState(false)
  const [nickname, setNickname] = useState(readName)
  useEffect(() => { if (isVisible) setNickname(readName()) }, [isVisible])
  const [detailsOpen, setDetailsOpen] = useState(false)
  const [managing, setManaging] = useState(false)
  useEffect(() => {
    if (sessionsOpen) return
    setTab('chats')
    setManaging(false)
    setQuery('')
    setDeleting('')
    setRenamingId(null)
  }, [sessionsOpen])
  const [slashOpen, setSlashOpen] = useState(false)
  const [moreCommands, setMoreCommands] = useState(false)
  const [renameDraft, setRenameDraft] = useState('')
  const [pickerOpen, setPickerOpen] = useState(false)
  const [taskSheetOpen, setTaskSheetOpen] = useState(false)
  const [taskPrefill, setTaskPrefill] = useState<TaskForm | null>(null)
  const [startingTask, setStartingTask] = useState(false)
  const taskSource = useRef('')
  const connectingTask = useRef<{ form: TaskForm; session: string; source: string } | null>(null)
  const [activeTask, setActiveTask] = useState<{
    sessionId: string
    mode: TaskMode
    project: string
    goal: string
  } | null>(null)
  const [review, setReview] = useState<{ draft: LocalDraft; source: string; session: string } | null>(null)
  const reading = useRef(false)
  const visibleNow = useRef(isVisible)
  visibleNow.current = isVisible
  const [draft, updateDraft, draftMap] = useSessionDraft(sessions, activeId, emptyDraft, archive?.initial?.drafts)
  const drafts = useMemo(() => Object.fromEntries(draftMap), [draftMap])
  const { text: input, images: pendingImages, files: pendingFiles } = draft
  const setInput = useCallback((text: string | ((prev: string) => string)) => updateDraft(old => ({
    ...old, text: typeof text === 'function' ? text(old.text) : text,
  })), [updateDraft])
  const openPicker = () => {
    setSlashOpen(false)
    setSessionsOpen(false)
    setPickerOpen(true)
  }
  const [projectRunning, setProjectRunning] = useState(false)
  const projectAction = projectCommand.exec(input.trimStart().replace(/^／/, '/'))?.[1]
  const [sending, setSending] = useState(false)
  const [streamingText, setStreamingText] = useState('')
  const [debugReasoning, setDebugReasoning] = useState('')
  const debugReasoningRef = useRef('')
  const [streamingSteps, setStreamingSteps] = useState<WhaleNativeChatStep[]>([])
  const savedAgenda = useRef<WhaleNativeChatStep[]>([])
  const [received, setReceived] = useState(false)
  const [streamingPhase, setStreamingPhase] = useState('')
  const [liveParts, setLiveParts] = useState<WhaleMsgPart[]>([])
  const livePartsRef = useRef<WhaleMsgPart[]>([])
  const [openPage, setOpenPage] = useState<{ title: string; body: string } | null>(null)
  const [activeSteerIds, setActiveSteerIds] = useState<string[]>([])
  const workers = useWorkers(bridge, isVisible)
  const activeWorkers = workerHighlights(workers.items ?? [])
  const [waitElapsedSec, setWaitElapsedSec] = useState(0)
  const petSyncCursorRef = useRef(0)
  useEffect(() => {
    try {
      const saved = Number(window.localStorage.getItem('whale.petSyncCursor.v1') || '0')
      if (Number.isFinite(saved) && saved > 0) petSyncCursorRef.current = saved
    } catch { /* Storage can be unavailable. */ }
  }, [])
  const [copiedId, setCopiedId] = useState<string | null>(null)
  const [recording, setRecording] = useState(false)
  const [transcribing, setTranscribing] = useState(false)
  const [voiceNote, setVoiceNote] = useState('')
  const [voicePartial, setVoicePartial] = useState('')
  const [uploadNotice, setUploadNotice] = useState('')
  const anyOverlayOpen = !!guideOpen || !!review || detailsOpen || !!preview || pickerOpen || sessionsOpen || workspaceOpen || openPage !== null || slashOpen || taskSheetOpen || !!workers.selected
  useChatPresence(bridge, isVisible && !anyOverlayOpen)
  const [browserTakeover, setBrowserTakeover] = useState<{ takeoverId: string; url: string; reason: string; kind: string } | null>(null)
  const activeRequestRef = useRef<string | null>(null)
  const quickTaskActiveRef = useRef(false)
  const turnIndexRef = useRef<Record<string, number>>({})
  const awaitingAckAtRef = useRef(0)
  const [followUps, setFollowUps] = useState<FollowUp[]>([])
  const inputRef = useRef<HTMLTextAreaElement>(null)
  // A native dialog restores focus to the previous input. After a successful save
  // release it so the keyboard doesn't reopen on top of the main navigation.
  const dismissAfterSave = useRef(false)
  useEffect(() => {
    if (!review && dismissAfterSave.current) {
      dismissAfterSave.current = false
      inputRef.current?.blur()
    }
  }, [review])
  useLayoutEffect(() => {
    // Let the engine wrap and shrink the composer, including after rotation.
    // Only older WebViews need a synchronous scrollHeight measurement.
    if (typeof CSS !== 'undefined' && CSS.supports?.('field-sizing', 'content')) return
    const el = inputRef.current
    if (!el) return
    if (!input) {
      el.style.height = ''
      return
    }
    el.style.height = 'auto'
    el.style.height = `${Math.min(el.scrollHeight, 112)}px`
  }, [input])
  const fileInputRef = useRef<HTMLInputElement>(null)
  useEffect(() => {
    if (!voiceNote || voiceNote === '__recording__' || voiceNote === '__transcribing__') return
    const timer = window.setTimeout(() => setVoiceNote(''), 4500)
    return () => window.clearTimeout(timer)
  }, [voiceNote])

  useEffect(() => {
    if (!uploadNotice) return
    const timer = window.setTimeout(() => setUploadNotice(''), 4000)
    return () => window.clearTimeout(timer)
  }, [uploadNotice])

  useBackLayer(isVisible && anyOverlayOpen, () => {
    workers.open(null)
    setGuideOpen(false)
    setReview(null)
    setTaskSheetOpen(false)
    setPickerOpen(false)
    setOpenPage(null)
    setPreview('')
    setWorkspaceOpen(false)
    setSessionsOpen(false)
    setDetailsOpen(false)
    setSlashOpen(false)
  }, savingLocal || startingTask)
  useEffect(() => {
    if (isVisible) return
    setGuideOpen(false)
    setReview(null)
    setSessionsOpen(false)
    setDetailsOpen(false)
    setSlashOpen(false)
    setPreview('')
    setPickerOpen(false)
    setWorkspaceOpen(false)
    setOpenPage(null)
    setTaskSheetOpen(false)
  }, [isVisible])

  useEffect(() => {
    const onTakeover = (ev: Event) => {
      const detail = (ev as CustomEvent<{ takeoverId: string; url: string; reason: string; kind: string }>).detail
      if (detail?.takeoverId) setBrowserTakeover(detail)
    }
    window.addEventListener('whale:browser-takeover', onTakeover)
    return () => {
      window.removeEventListener('whale:browser-takeover', onTakeover)
    }
  }, [])
  const widgetExtractCache = useRef<Map<string, { text: string; parsed: ReturnType<typeof extractWhaleWidgets> }>>(new Map())
  const extractCachedWidgets = (id: string, text: string): ReturnType<typeof extractWhaleWidgets> => {
    const key = `${id}:${text.length}`
    const cache = widgetExtractCache.current
    const hit = cache.get(key)
    if (hit !== undefined && hit.text === text) return hit.parsed
    const parsed = extractWhaleWidgets(text, false)
    if (cache.size >= 160) {
      const oldest = cache.keys().next().value
      if (oldest !== undefined) cache.delete(oldest)
    }
    cache.set(key, { text, parsed })
    return parsed
  }

  const openReport = (pageId: string, title: string) => {
    try {
      const stored = window.localStorage.getItem('whale.reportPages.v1')
      const pages = stored ? JSON.parse(stored) as Record<string, { title?: string; body?: string }> : {}
      const body = pages[pageId]?.body || ''
      setOpenPage({ title: pages[pageId]?.title || title, body: body || '这份报告没有留在本地。' })
    } catch {
      setOpenPage({ title, body: '这份报告没有留在本地。' })
    }
  }

  const [resolvingApprovalId, setResolvingApprovalId] = useState<string | null>(null)
  const resolvingCard = useRef('')
  const [unconfirmed, setUnconfirmed] = useState('')
  const putReceipt = useCallback((id: string, state: string, note: string) => {
    if (hasApproval(livePartsRef.current, id)) {
      const next = recordApproval(livePartsRef.current, id, state, note)
      livePartsRef.current = next
      setLiveParts(next)
    }
    setSessions(old => old.map(session => {
      if (!session.messages.some(item => hasApproval(item.parts, id))) return session
      return { ...session, messages: session.messages.map(item =>
        item.parts && hasApproval(item.parts, id)
          ? { ...item, parts: recordApproval(item.parts, id, state, note) }
          : item) }
    }))
    setUnconfirmed(current => current === id ? '' : current)
  }, [])
  const [undoneMemoryIds, setUndoneMemoryIds] = useState<Record<string, boolean>>({})
  const resolveApproval = async (approvalId: string, accept: boolean) => {
    if (!approvalId || resolvingCard.current) return
    resolvingCard.current = approvalId
    setResolvingApprovalId(approvalId)
    setUnconfirmed('')
    try {
      const res = await bridge.companionDashboard?.({ operation: 'resolveToolApproval', id: approvalId, accept }) as { ok?: boolean; status?: string; executed?: boolean; already?: boolean; reply?: string; continuation?: string } | undefined
      const nextState = approvalStateFromResult(accept, res)
      const resultNote = typeof res?.reply === 'string' && res.reply.trim() ? res.reply.trim() : ''
      if (nextState === 'pending') setUnconfirmed(approvalId)
      else putReceipt(approvalId, nextState, resultNote)
      if (accept && res?.ok && res.continuation && /^[0-9a-f]{8} ap-[0-9a-f]{8}$/.test(res.continuation)
        && activeSessionIdRef.current === currentSession.id && !activeRequestRef.current) {
        void sendTextRef.current('继续完成已确认后的剩余事项', undefined,
          { entrustAction: 'carry ' + res.continuation, skipAppendUser: true })
      }
    } catch {
      setUnconfirmed(approvalId)
    } finally {
      resolvingCard.current = ''
      setResolvingApprovalId(current => (current === approvalId ? null : current))
    }
  }

  const undoMemory = async (id: string, kind: ActionReceipt['undoKind'] = 'delete') => {
    if (undoneMemoryIds[id]) return
    try {
      if (kind === 'restore') {
        await bridge.companionDashboard?.({ operation: 'memoryForgetUndo', token: id })
      } else {
        await bridge.companionDashboard?.({ operation: 'memoryUndo', id })
      }
      setUndoneMemoryIds(prev => ({ ...prev, [id]: true }))
    } catch { /* 撤销失败时回执仍留着，用户可以去记忆页处理 */ }
  }

  const renderPartBody = (msg: WhaleChatMessage, part: WhaleMsgPart, index: number) => {
    const key = `${msg.id}-part-${index}`
    if (part.kind === 'progress') {
      return <p key={key} className={`whale-progress is-${part.level}${msg.id === 'live' ? ' is-live' : ''}`}>{visibleStepLabel(part.text)}</p>
    }
    if (part.kind === 'task') {
      const task = workers.items?.find(item => item.id === part.taskId)
      return <button key={key} type="button" className="whale-task-chip"
        onClick={() => task ? workers.open(task) : onNavigate('assistant-workers')}>
        <CircleCheckBig size={15}/>{task?.title || (en ? 'View background tasks' : '查看后台任务')}
      </button>
    }
    if (part.kind === 'attachment') {
      return <ChatMediaCard key={key} bridge={bridge} fileName={part.fileName} />
    }
    if (part.kind === 'page') {
      return (
        <button key={key} type="button" className="whale-page-card" onClick={() => openReport(part.pageId, part.title)}>
          <FileText size={14} aria-hidden="true" />
          <span>{part.title} · {part.summary}</span>
        </button>
      )
    }
    if (part.kind === 'card' && part.card.type === 'approval') {
      const state = typeof part.card.state === 'string' ? part.card.state : 'pending'
      const approvalId = typeof part.card.approvalId === 'string' ? part.card.approvalId : ''
      const view = approvalCardCopy(state)
      const busy = !!resolvingApprovalId || !approvalId
      return (
        <div key={key} className="whale-approval-card">
          {view.actionable && <strong>{t('需要你确认')}</strong>}
          <p>{formatApprovalSummary(typeof part.card.summary === 'string' ? part.card.summary : '')}</p>
          {view.actionable && unconfirmed === approvalId && <p role="alert">
            {en ? 'No receipt yet. Check the result before retrying.' : '还没收到回执，请核对结果后再试。'}
          </p>}
          {view.actionable ? (
            <div className="whale-receipt-btns">
              <button type="button" className="whale-receipt-btn is-primary" disabled={busy} onClick={() => { void resolveApproval(approvalId, true) }}>
                {en ? 'Approve' : '批准'}
              </button>
              <button type="button" className="whale-receipt-btn" disabled={busy} onClick={() => { void resolveApproval(approvalId, false) }}>
                {en ? 'Skip' : '先不做'}
              </button>
            </div>
          ) : (
            <p className="whale-progress">{typeof part.card.resultNote === 'string' && part.card.resultNote ? part.card.resultNote : t(view.detail)}</p>
          )}
        </div>
      )
    }
    const markdown = part.kind === 'ack' || part.kind === 'text' || part.kind === 'final' ? part.text : ''
    if (!markdown.trim()) return null
    const extracted = extractCachedWidgets(key, markdown)
    return (
      <div key={key} className="whale-part-block">
        {extracted.cleanMarkdown && (
          <ChatMarkdown
            className={`whale-msg-bubble whale-markdown${part.kind === 'ack' ? ' is-ack' : ''}${part.kind === 'final' ? ' is-final' : ''}`}
            text={extracted.cleanMarkdown}
            />
        )}
        {part.kind === 'final' && part.unverified && part.unverified.length > 0 && (
          <p className="whale-unverified">未验证：{part.unverified.map(s => s.replace(/\*\*|__/g, '')).join('；')}</p>
        )}
        {extracted.widgets.map((wSpec, wIdx) => (
          <ChatWidgetCard
            key={`${key}-w-${wIdx}`}
            spec={wSpec}
            storageKey={`${key}-${wIdx}`}
            onSaveToWorkshop={prompt => { void sendText(prompt) }}
            onSendAction={prompt => { void sendText(prompt) }}
          />
        ))}
      </div>
    )
  }

  const currentSession = useMemo(
    () => sessions.find(s => s.id === activeId) ?? sessions[0],
    [sessions, activeId],
  )
  const messages = currentSession.messages
  const reader = useTranscriptWindow(currentSession.id, messages, isVisible, sending)
  const { begin, end } = reader
  // 插话已经按发送顺序放进 messages。这里再把仍在输出的助手行固定到这些消息之后，
  // 避免流式气泡画在后发的用户消息上面。
  const composing = sending || startingVoice || recording || transcribing || uploading || followUps.length > 0
  const local = useComposerAction({
    bridge, en, session: currentSession.id, source: input.trim(),
    enabled: isVisible && !anyOverlayOpen && !composing && !projectRunning && !pendingImages.length && !pendingFiles.length,
    review: draft => {
      inputRef.current?.blur()
      setReview({ draft, source: input.trim(), session: currentSession.id })
    },
    clear: source => {
      setInput(previous => previous.trim() === source ? '' : previous)
      inputRef.current?.blur()
    },
  })
  const locked = composing || local.busy || savingLocal
  const matching = useMemo(() => {
    if (!sessionsOpen) return []
    const term = query.trim().toLowerCase()
    return sessions.filter(s => (!!s.trashed === (tab === 'trash')) && (tab === 'trash' || tab === 'results' || !!s.archived === (tab === 'archive')) &&
      (!term || s.title.toLowerCase().includes(term) || s.messages.some(m => m.text.toLowerCase().includes(term))))
      .sort((a,b) => Number(!!b.pinned) - Number(!!a.pinned) || b.updatedAt - a.updatedAt)
  }, [sessions, sessionsOpen, tab, query])
  const transcript = useMemo(() => orderTranscript([
    ...messages.slice(begin, end).map(message => ({
      id: message.id,
      role: message.role,
      message,
    })),
    ...(sending ? [{ id: 'live-assistant', role: 'assistant' as const, open: true }] : []),
  ]), [messages, sending, begin, end])
  const settledMessages = useMemo(() => transcript.flatMap(row => row.message ? [row.message] : []), [transcript])
  const userByTurnId = useMemo(() => {
    const map = new Map<string, WhaleChatMessage>()
    for (const m of settledMessages) {
      if (m.role === 'user' && m.turnId) map.set(m.turnId, m)
    }
    return map
  }, [settledMessages])
  const showLiveReply = end === messages.length && transcript.some(row => row.open)
  const showArchiveHint = !sending && looksLikeArchivableContent(input) && !input.startsWith('帮我把下面内容存入')

  useEffect(() => {
    setTaskSheetOpen(false)
    setTaskPrefill(null)
  }, [activeId])

  const activeSessionIdRef = useRef(currentSession.id)
  activeSessionIdRef.current = currentSession.id
  useEffect(() => {
    if (!isVisible) return
    const owner = sessionStorage.getItem('whale.openSession')
    if (!owner) return
    sessionStorage.removeItem('whale.openSession')
    const target = sessions.find(s => s.id === owner && !s.trashed)
    if (target && !locked) setActiveId(target.id)
    else setUploadNotice(locked ? t('请先结束当前操作再切换会话') : t('未找到原会话，请在历史中查找'))
  }, [isVisible, sessions, locked])

  const latestPersistRef = useRef({ sessions, activeSessionId: currentSession.id, drafts })
  latestPersistRef.current = { sessions, activeSessionId: currentSession.id, drafts }
  const flushSessionsToStorage = useCallback(() => {
    const snapshot = latestPersistRef.current
    if (archive) {
      void archive.save(snapshot).then(() => {
        setHistoryError(false)
        // Retire legacy copies only after the replacement transaction commits.
        for (const key of [SESSIONS_STORAGE_KEY, LEGACY_STORAGE_KEY]) {
          const raw = window.localStorage.getItem(key)
          if (raw && Array.isArray(JSON.parse(raw))) window.localStorage.removeItem(key)
        }
      }).catch(() => setHistoryError(true))
      return
    }
    try {
      localStorage.setItem(SESSIONS_STORAGE_KEY, JSON.stringify(snapshot.sessions))
      localStorage.setItem(ACTIVE_SESSION_KEY, snapshot.activeSessionId)
    } catch { setHistoryError(true) }
  }, [archive])
  useEffect(flushSessionsToStorage, [sessions, currentSession.id, flushSessionsToStorage])
  useEffect(() => {
    const timer = window.setTimeout(flushSessionsToStorage, 220)
    return () => window.clearTimeout(timer)
  }, [drafts, flushSessionsToStorage])
  useEffect(() => {
    const onHide = () => { if (document.visibilityState === 'hidden') flushSessionsToStorage() }
    window.addEventListener('pagehide', flushSessionsToStorage)
    document.addEventListener('visibilitychange', onHide)
    return () => {
      flushSessionsToStorage()
      window.removeEventListener('pagehide', flushSessionsToStorage)
      document.removeEventListener('visibilitychange', onHide)
    }
  }, [flushSessionsToStorage])

  useLayoutEffect(() => {
    setActions('')
    setPreview('')
  }, [activeId])
  useEffect(() => {
    if (!bridge.addWhaleChatListener) return
    let disposed = false
    let cleanup: (() => Promise<void>) | undefined
    let pendingDelta = ''
    let reasoningDirty = false
    let flushRaf: number | null = null
    const flushStreamFrame = () => {
      flushRaf = null
      if (disposed || !activeRequestRef.current) return
      if (pendingDelta) {
        const chunk = pendingDelta
        pendingDelta = ''
        setStreamingText(prev => prev + chunk)
      }
      if (reasoningDirty) {
        reasoningDirty = false
        if (debugReasoningEnabled()) setDebugReasoning(debugReasoningRef.current)
      }
    }
    const resetStreamFrame = () => {
      pendingDelta = ''
      reasoningDirty = false
      if (flushRaf !== null) {
        window.cancelAnimationFrame(flushRaf)
        flushRaf = null
      }
    }
    resetStreamFrameRef.current = resetStreamFrame
    const scheduleStreamFlush = () => {
      if (flushRaf === null) {
        flushRaf = window.requestAnimationFrame(flushStreamFrame)
      }
    }
    void bridge.addWhaleChatListener(event => {
      if (disposed || !activeRequestRef.current || event.requestId !== activeRequestRef.current) return
      setReceived(true)
      if (event.type === 'delta' && event.text) {
        pendingDelta += event.text
        scheduleStreamFlush()
      } else if (event.type === 'reasoning' && event.text && debugReasoningEnabled()) {
        debugReasoningRef.current += event.text
        reasoningDirty = true
        scheduleStreamFlush()
      } else if (event.type === 'step' && event.step) {
        if (quickTaskActiveRef.current) return
        if (flushRaf !== null) {
          window.cancelAnimationFrame(flushRaf)
          flushStreamFrame()
        }
        const step = event.step
        if (agendaTarget(step)) {
          savedAgenda.current.push(step)
          invalidateDayBook(bridge)
        }
        setStreamingSteps(prev => [...prev, step])
        // A tool event ends the initial thinking pose. Later explicit phases still win.
        setStreamingPhase(current => current === 'thinking' ? '' : current)
      } else if (event.type === 'ack' || event.type === 'interim' || event.type === 'progress' || event.type === 'approval' || event.type === 'task_update') {
        if (quickTaskActiveRef.current && (event.type === 'progress' || event.type === 'task_update')) return
        if (event.type === 'ack' && awaitingAckAtRef.current > 0) {
          const latencyMs = Date.now() - awaitingAckAtRef.current
          awaitingAckAtRef.current = 0
          void bridge.companionDashboard?.({ operation: 'quietMetricAck', latencyMs })
        }
        if (event.type === 'interim' && event.text) {
          if (flushRaf !== null) {
            window.cancelAnimationFrame(flushRaf)
            flushStreamFrame()
          }
          setStreamingText(prev => peelStreamedInterim(prev, event.text || ''))
        }
        const next = applyChatEvent(livePartsRef.current, event)
        livePartsRef.current = next
        setLiveParts(next)
      } else if (event.type === 'phase' && event.phase) {
        if (event.phase === 'restarting') {
          pendingDelta = ''
          reasoningDirty = false
          if (flushRaf !== null) {
            window.cancelAnimationFrame(flushRaf)
            flushRaf = null
          }
          setStreamingText('')
        }
        setStreamingPhase(event.phase)
      }
    }).then(handle => {
      if (disposed) {
        void handle.remove()
      } else {
        cleanup = () => handle.remove()
      }
    }).catch(() => {})
    return () => {
      disposed = true
      if (flushRaf !== null) window.cancelAnimationFrame(flushRaf)
      if (cleanup) void cleanup()
    }
  }, [bridge])

  const updateSessionMessages = (sessionId: string, updater: (prev: WhaleChatMessage[]) => WhaleChatMessage[], autoTitle?: string, modelTurn?: number) => {
    setSessions(prev => prev.map(session => {
      if (session.id !== sessionId) return session
      const nextMsgs = updater(session.messages)
      const nextTitle = autoTitle && (session.title === '新对话' || session.title.trim() === '')
        ? autoTitle.slice(0, 18)
        : session.title
      return {
        ...session,
        title: nextTitle,
        updatedAt: Date.now(),
        messages: nextMsgs,
        ...(typeof modelTurn === 'number' ? { modelTurn, rebuildHistory: false } : {}),
      }
    }))
  }

  const settledOutboxRef = useRef<Set<string>>(new Set())

  useEffect(() => {
    const onAssistantPush = (ev: Event) => {
      const detail = (ev as CustomEvent<{ reply?: string; source?: string; title?: string; outboxKey?: string; sessionId?: string }>).detail
      const reply = detail?.reply?.trim()
      if (!reply) return
      const outboxKey = detail?.outboxKey?.trim()
      if (outboxKey) {
        if (settledOutboxRef.current.has(outboxKey)) return
        settledOutboxRef.current.add(outboxKey)
        void bridge.companionDashboard?.({ operation: 'settleOutbox', key: outboxKey }).catch(() => undefined)
      }
      if (detail?.source === 'tool_approval' && outboxKey) {
        const match = /^approval(-failed)?:(ap-[a-z0-9-]+)$/i.exec(outboxKey)
        if (match) {
          const id = match[2]
          const known = resolvingCard.current === id || hasApproval(livePartsRef.current, id)
            || latestPersistRef.current.sessions.some(s => s.messages.some(item => hasApproval(item.parts, id)))
          if (known) {
            putReceipt(id, match[1] ? 'failed' : 'accepted', reply)
            return
          }
        }
      }
      const pushed: WhaleChatMessage = {
        id: `push-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
        role: 'assistant',
        text: reply,
        reminderKey: detail?.source === 'reminder' ? outboxKey ?? '' : undefined,
        local: true,
        model: detail?.source === 'side_lane' ? 'side-lane-fast' : 'coordinator',
      }
      const requestedId = detail?.sessionId?.trim()
      setSessions(prev => {
        const targetId = requestedId && prev.some(s => s.id === requestedId) ? requestedId : activeId
        return prev.map(session => {
          if (session.id !== targetId) return session
          return {
            ...session,
            updatedAt: Date.now(),
            messages: [...session.messages, pushed],
          }
        })
      })
    }
    window.addEventListener('whale:assistant-push', onAssistantPush)
    void bridge.companionDashboard?.({ operation: 'flushOutbox' }).catch(() => undefined)
    return () => window.removeEventListener('whale:assistant-push', onAssistantPush)
  }, [activeId, bridge, putReceipt])

  const startNewSession = () => {
    if (locked) return
    setQuery('')
    setTab('chats')
    setFollowUps([])

    resetStreamFrameRef.current?.()
    activeRequestRef.current = null
    livePartsRef.current = []
    setLiveParts([])
    setStreamingText('')
    debugReasoningRef.current = ''
    setDebugReasoning('')
    setStreamingSteps([])
    setStreamingPhase('')
    setSending(false)
    setProjectRunning(false)
    setActiveTask(null)
    setActiveSteerIds([])
    const now = Date.now()
    petSyncCursorRef.current = now
    try { window.localStorage.setItem('whale.petSyncCursor.v1', String(now)) } catch { /* ignore */ }
    const fresh = createSession()
    setSessions(prev => [fresh, ...prev])
    setActiveId(fresh.id)
    setSessionsOpen(false)
    setSlashOpen(false)
  }

  const deleteSession = (id: string) => {
    if (locked) return
    setDeleting('')
    delete turnIndexRef.current[id]
    void bridge.whaleNativeChat({ message: '', sessionId: id, resetSession: true }).catch(() => undefined)
    setSessions(prev => {
      const remaining = prev.filter(s => s.id !== id)
      if (remaining.length === 0) {
        const fresh = createSession()
        setActiveId(fresh.id)
        return [fresh]
      }
      if (activeId === id) setActiveId(remaining[0].id)
      return remaining
    })
  }

  const focusMessage = (session: WhaleChatSession, index: number) => {
    if (locked) return
    setActiveId(session.id)
    setSessionsOpen(false)
    setSlashOpen(false)
    setQuery('')
    reader.focus(session.id, session.messages, index)
  }

  const commitRename = (id: string) => {
    const clean = renameDraft.trim()
    if (clean) {
      setSessions(prev => prev.map(s => (s.id === id ? { ...s, title: clean.slice(0, 28) } : s)))
    }
    setRenamingId(null)
    setRenameDraft('')
  }

  const sendTextRef = useRef<(raw: string, overrideImages?: string[], options?: {entrustAction: string, skipAppendUser: boolean}) => Promise<void>>(async () => {})
  useEffect(() => {
    const winWithPending = window as Window & { __whalePendingAsk?: { prompt: string; image?: string } }
    const dispatchAskDetail = (detail: string | { prompt?: string; image?: string } | undefined) => {
      if (typeof detail === 'string' && detail.trim()) {
        void sendTextRef.current(detail.trim())
      } else if (detail && typeof detail === 'object' && typeof detail.prompt === 'string' && detail.prompt.trim()) {
        const imgs = typeof detail.image === 'string' && detail.image.startsWith('data:image/') ? [detail.image] : undefined
        void sendTextRef.current(detail.prompt.trim(), imgs)
      }
    }
    const onMiniAppAsk = (ev: Event) => {
      if (winWithPending.__whalePendingAsk) {
        delete winWithPending.__whalePendingAsk
      }
      dispatchAskDetail((ev as CustomEvent<string | { prompt?: string; image?: string }>).detail)
    }
    window.addEventListener('whale-miniapp-ask', onMiniAppAsk)
    if (winWithPending.__whalePendingAsk) {
      const queued = winWithPending.__whalePendingAsk
      delete winWithPending.__whalePendingAsk
      window.setTimeout(() => dispatchAskDetail(queued), 20)
    }
    return () => window.removeEventListener('whale-miniapp-ask', onMiniAppAsk)
  }, [])

  useVisiblePoll(isVisible, 4000, async () => {
    try {
      const cursor = petSyncCursorRef.current
      const res = await bridge.companionDashboard?.({ operation: 'sharedChatRead', sinceMs: cursor })
      const rows = Array.isArray(res?.messages) ? (res.messages as Array<{ id?: string; role?: string; text?: string; source?: string; atMs?: number; sessionId?: string }>) : []
      const petRows = rows.filter(r => r.source === 'pet' && typeof r.id === 'string' && typeof r.text === 'string' && (r.role === 'user' || r.role === 'assistant') && Number(r.atMs ?? 0) > cursor)
      if (petRows.length === 0) return
      const maxAt = Math.max(...petRows.map(r => Number(r.atMs ?? 0)))
      if (maxAt > petSyncCursorRef.current) {
        petSyncCursorRef.current = maxAt
        try { window.localStorage.setItem('whale.petSyncCursor.v1', String(maxAt)) } catch { /* ignore */ }
      }
      setSessions(prev => {
        if (prev.length === 0) return prev
        const inboxId = 'pet-inbox'
        const defaultTargetId = inboxId
        const bySession = new Map<string, typeof petRows>()
        for (const row of petRows) {
          const rowSessionId = typeof row.sessionId === 'string' && prev.some(s => s.id === row.sessionId)
            ? row.sessionId
            : defaultTargetId
          const bucket = bySession.get(rowSessionId) ?? []
          bucket.push(row)
          bySession.set(rowSessionId, bucket)
        }
        const targets = bySession.has(inboxId) && !prev.some(s => s.id === inboxId)
          ? [...prev, { ...createSession(t('桌宠收件箱')), id: inboxId }] : prev
        return targets.map(sess => {
          const incoming = bySession.get(sess.id)
          if (!incoming || incoming.length === 0) return sess
          const seenIds = new Set(sess.messages.map(m => m.id))
          const recentWindow = sess.messages.slice(-4)
          const additions: WhaleChatMessage[] = []
          for (const r of incoming) {
            if (seenIds.has(r.id!)) continue
            const atMs = Number(r.atMs ?? Date.now())
            const dupRecent = recentWindow.some(m =>
              m.role === r.role &&
              m.text.trim() === r.text!.trim() &&
              typeof m.createdAt === 'number' &&
              Math.abs(m.createdAt - atMs) <= 15_000,
            )
            if (dupRecent) continue
            seenIds.add(r.id!)
            additions.push({ id: r.id!, role: r.role as 'user' | 'assistant', text: r.text!, createdAt: atMs })
          }
          if (additions.length === 0) return sess
          return { ...sess, updatedAt: Date.now(), messages: [...sess.messages, ...additions] }
        })
      })
    } catch { /* ignore in browser */ }
  })

  useEffect(() => {
    if (!sending || streamingPhase !== 'cancelling') { setCancelStalled(false); return }
    const timer = setTimeout(() => setCancelStalled(true), 8000)
    return () => clearTimeout(timer)
  }, [sending, streamingPhase])

  const cancelCurrentTurn = async (): Promise<void> => {
    const reqId = activeRequestRef.current
    if (!reqId) return
    updateSessionMessages(activeId, prev => prev.map(m => m.delivery === 'queued'
      ? { ...m, delivery: 'cancelled', local: true } : m))
    setFollowUps([])
    setStreamingPhase('cancelling')
    try {
      const res = await bridge.whaleNativeChatCancel?.({ requestId: reqId, scope: 'foreground' })
      if (!res?.ok && activeRequestRef.current === reqId) setCancelStalled(true)
    } catch {
      if (activeRequestRef.current === reqId) setCancelStalled(true)
    }
  }

  const extractVideoKeyframes = async (file: File): Promise<{ frames: string[]; durationSec: number }> => {
    const url = URL.createObjectURL(file)
    try {
      const video = document.createElement('video')
      video.src = url
      video.muted = true
      video.playsInline = true
      await new Promise<void>((resolve, reject) => {
        video.onloadedmetadata = () => resolve()
        video.onerror = () => reject(new Error('video load failed'))
      })
      const duration = Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 1
      const points = [0.1, 0.5, 0.85].map(r => Math.min(Math.max(0.05, duration * r), Math.max(0.05, duration - 0.05)))
      const canvas = document.createElement('canvas')
      const scale = Math.min(1, 720 / Math.max(video.videoWidth || 720, 1))
      canvas.width = Math.max(160, Math.round((video.videoWidth || 720) * scale))
      canvas.height = Math.max(120, Math.round((video.videoHeight || 480) * scale))
      const ctx = canvas.getContext('2d')
      const frames: string[] = []
      for (const sec of points) {
        video.currentTime = sec
        await new Promise<void>(resolve => {
          video.onseeked = () => resolve()
          setTimeout(resolve, 600)
        })
        if (ctx) {
          ctx.drawImage(video, 0, 0, canvas.width, canvas.height)
          frames.push(canvas.toDataURL('image/jpeg', 0.78))
        }
      }
      return { frames, durationSec: Math.round(duration) }
    } finally {
      URL.revokeObjectURL(url)
    }
  }

  const handleImagePick = async (files: FileList | null): Promise<void> => {
    if (!files || files.length === 0) return
    const picked: string[] = []
    const uploadedDocs: Array<{ fileName: string; absolutePath: string; bytes: number }> = []
    const notices: string[] = []
    let videoHint = ''
    for (const file of Array.from(files)) {
      if (file.type.startsWith('image/') || file.type.startsWith('video/')) {
        if (pendingImages.length + picked.length >= 3) {
          notices.push(t('单次最多附带 3 张图片，已保留前 3 张'))
          continue
        }
      } else if (pendingFiles.length + uploadedDocs.length >= 4) {
        notices.push(t('单次最多附带 4 个文档，已跳过多余文件'))
        continue
      }
      try {
        if (file.type.startsWith('video/')) {
          const { frames, durationSec } = await extractVideoKeyframes(file)
          picked.push(...frames)
          videoHint = `请分析这段视频（时长约 ${durationSec} 秒，已自动抽取 3 张关键帧）`
        } else if (file.type.startsWith('image/')) {
          const dataUrl = await compressImageToDataUrl(file)
          if (dataUrl) picked.push(dataUrl)
        } else if (file.size > 15 * 1024 * 1024) {
          notices.push(t('文件超过 15 MB 上限，无法上传'))
        } else {
          const dataUrl = await new Promise<string>((resolve, reject) => {
            const reader = new FileReader()
            reader.onerror = () => reject(new Error('读取文档失败'))
            reader.onload = () => resolve(typeof reader.result === 'string' ? reader.result : '')
            reader.readAsDataURL(file)
          })
          if (dataUrl && bridge.companionDashboard) {
            const res = await bridge.companionDashboard({
              operation: 'uploadChatFile',
              fileName: file.name,
              base64: dataUrl,
            }) as { ok?: boolean; fileName?: string; absolutePath?: string; bytes?: number }
            if (res?.ok && res.absolutePath) {
              uploadedDocs.push({
                fileName: res.fileName || file.name,
                absolutePath: res.absolutePath,
                bytes: Number(res.bytes || file.size),
              })
            } else {
              notices.push(t('文件上传失败，请稍后重试'))
            }
          } else {
            notices.push(t('当前环境暂不支持上传文档'))
          }
        }
      } catch {
        notices.push(t('部分文件读取失败，已跳过'))
      }
    }
    if (picked.length > 0) {
      if (pendingImages.length + picked.length > 3) {
        notices.push(t('单次最多附带 3 张图片，已保留前 3 张'))
      }
    }
    if (picked.length || uploadedDocs.length) {
      updateDraft(old => ({
        text: videoHint && !old.text.trim() ? videoHint : old.text,
        images: [...old.images, ...picked].slice(0, 3),
        files: [...old.files, ...uploadedDocs].slice(0, 4),
      }))
    }
    if (notices.length > 0) {
      setUploadNotice([...new Set(notices)].join(' · '))
    }
  }

  const sendText = async (raw: string, overrideImages?: string[], options?: { entrustAction?: string; skipAppendUser?: boolean; replaceAssistantId?: string; composer?: boolean; queuedId?: string; taskDisplay?: string }): Promise<void> => {
    if (options?.composer && (startingVoice || uploading || transcribing || recording || local.busy || savingLocal)) return
    const attachedImages = overrideImages ?? (options?.composer ? pendingImages : [])
    const attachedDocs = options?.composer ? pendingFiles : []
    const baseText = raw.trim().replace(/^／(?=(?:mission|execute|pin|unpin|facts|discard|resume)(?:\s|$))/, '/') || (
      attachedDocs.length > 0
        ? t('请读取并分析我上传的文档，提炼核心要点。')
        : (attachedImages.length > 0 ? t('请帮我看看这张图并给出实用建议。') : '')
    )
    if (!baseText || projectRunning) return
    if (!sending && activeRequestRef.current) return
    const handoff = options?.entrustAction
    if (handoff && options?.skipAppendUser && (sending || input.trim() || pendingImages.length || pendingFiles.length)) return
    if (handoff && (sending || attachedDocs.length || attachedImages.length > 1 || (options?.entrustAction && (input.trim() || attachedImages.length)))) {
      setUploadNotice(t('请先处理输入框里的草稿。托付支持一段文字和一张通知截图。'))
      return
    }
    const isProject = projectCommand.test(baseText)
    if (isProject && (sending || attachedImages.length || attachedDocs.length)) {
      setUploadNotice(t('项目指令仅支持文字，请先移除附件并等待当前任务结束。'))
      return
    }
    const docHeader = attachedDocs.length > 0
      ? attachedDocs.map(d => `[已上传文档：uploads/${d.fileName}，路径：${d.absolutePath}，大小：${Math.max(1, Math.round(d.bytes / 1024))}KB]`).join('\n') + '\n'
      : ''
    const displayText = attachedDocs.length > 0
      ? `${attachedDocs.map(d => `📎 ${d.fileName}`).join(' · ')}\n${baseText}`
      : options?.taskDisplay ?? baseText
    const text = `${docHeader}${baseText}`
    const targetSessionId = currentSession.id
    const plain = (!options || options.composer) && !sending && !isProject && !attachedImages.length && !attachedDocs.length
    if (plain && (!input.trim() || input.trim() === baseText)) {
      if (!(options?.composer && local.dismissed) && studyRequest(baseText)) {
        setSlashOpen(false)
        inputRef.current?.blur()
        setGuideOpen('study')
        return
      }
      const draft = options?.composer && local.dismissed ? null : localDraft(baseText, Date.now())
      if (draft) {
        if (!input.trim()) setInput(baseText)
        if (draft.title.trim()) inputRef.current?.blur()
        setReview({ draft, source: baseText, session: targetSessionId })
        setSlashOpen(false)
        return
      }
    }
    // A short reply such as "好的" may answer a model question or continue a multi-step request.
    let quick = plain && !connected ? localConfirmation(baseText) : null
    // Let the native grammar decide. A compound or ambiguous request still needs a connection.
    if (!connected && plain && !quick && baseText.length <= 64 && /电量|音量|volume|battery/i.test(baseText)) {
      if (reading.current) return
      reading.current = true
      try {
        const result = await bridge.companionDashboard({ operation: 'deviceReading', text: baseText })
        if (result.ok === true && typeof result.reply === 'string' && result.reply.trim()) {
          quick = { reply: result.reply, emoji: '' }
        }
      } catch { /* Fall through to connection setup. */ }
      finally { reading.current = false }
      if (!visibleNow.current || activeSessionIdRef.current !== targetSessionId || activeRequestRef.current) return
    }
    if (quick) {
      const now = Date.now()
      const userMsg: WhaleChatMessage = {
        id: `u-${now}`,
        role: 'user',
        text: displayText,
        turnId: `t-${now}`,
        local: true,
        reactions: quick.emoji ? [{ by: 'assistant', emoji: quick.emoji }] : undefined,
      }
      const replyMsg: WhaleChatMessage = {
        id: `a-${now}`,
        role: 'assistant',
        text: quick.reply,
        turnId: `t-${now}`,
        local: true,
        parts: [{ kind: 'final', text: quick.reply }],
        reactions: quick.emoji ? [{ by: 'assistant', emoji: quick.emoji }] : undefined,
      }
      updateSessionMessages(targetSessionId, prev => [...prev, userMsg, replyMsg], baseText)
      setInput(previous => previous.trim() === baseText ? '' : previous)
      setSlashOpen(false)
      return
    }

    if (!connected && connect && !sending && !handoff && !isProject) {
      if (!input && raw) setInput(previous => previous || raw)
      connect()
      return
    }

    if (options?.composer) {
      updateDraft(old => old === draft ? emptyDraft : old)
      setSlashOpen(false)
    }

    // 运行中允许随时插话、补充或修正：不锁输入框，立即实时注入正在运行的 Agent 引擎。
    // 插话按发送顺序留在消息列表里，进行中的回复画在它下面，不能再抽到列表末尾单独挂到助手气泡之后。
    if (activeRequestRef.current) {
      const steerMsg: WhaleChatMessage = {
        id: `u-${Date.now()}-${Math.random().toString(36).slice(2, 5)}`,
        role: 'user',
        text: displayText,
        images: attachedImages.length > 0 ? attachedImages : undefined,
        submitText: docHeader ? text : undefined,
        files: attachedDocs.length ? attachedDocs : undefined,
        prompt: attachedDocs.length ? baseText : undefined,
        delivery: 'queued',
        steered: true,
        local: true,
      }
      updateSessionMessages(targetSessionId, prev => [...prev, steerMsg], baseText)
      setActiveSteerIds(prev => [...prev, steerMsg.id])
      // 先占队列位置，防止原任务先结束或多个插话逆序返回。
      const reqId = activeRequestRef.current
      const ready = attachedImages.length > 0 || !bridge.whaleNativeChatSteer
      setFollowUps(old => [...old, { sessionId: targetSessionId, message: steerMsg, ready }])
      if (ready) return
      setStreamingPhase('steering')
      let delivered = false
      try {
        delivered = Boolean((await bridge.whaleNativeChatSteer?.({ requestId: reqId, message: text }))?.steered)
      } catch { /* 原生插话失败，保留原始消息排队重发 */ }
      if (delivered) updateSessionMessages(targetSessionId, prev => prev.map(m =>
        m.id === steerMsg.id && m.delivery === 'queued' ? { ...m, delivery: undefined } : m))
      setFollowUps(old => delivered
        ? old.filter(item => item.message.id !== steerMsg.id)
        : old.map(item => item.message.id === steerMsg.id ? { ...item, ready: true } : item))
      return
    }

    const quickTaskIntent = handoff ? { command: '/entrust ' + handoff } : null
    const requestId = `req-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
    awaitingAckAtRef.current = Date.now()
    const userMsg: WhaleChatMessage = {
      id: `u-${Date.now()}`,
      delivery: 'sending',
      role: 'user',
      text: displayText,
      turnId: requestId,
      local: isProject || Boolean(quickTaskIntent) || undefined,
      submitText: docHeader || options?.taskDisplay ? text : undefined,
      files: attachedDocs.length ? attachedDocs : undefined,
      prompt: attachedDocs.length ? baseText : undefined,
      images: attachedImages.length > 0 ? attachedImages : undefined,
    }
    reader.latest()
    if (options?.skipAppendUser) {
      if (options.queuedId) {
        updateSessionMessages(targetSessionId, prev => prev.map(m => m.id === options.queuedId
          ? { ...m, local: false, steered: false, delivery: "sending" } : m))
      }
    } else {
      updateSessionMessages(targetSessionId, prev => [...prev, userMsg], options?.taskDisplay ?? baseText)
    }
    setSlashOpen(false)
    setProjectRunning(isProject || Boolean(handoff))
    const parsedTask = isProject ? parseTaskCommand(baseText) : null
    setActiveTask(
      parsedTask
        ? {
            sessionId: targetSessionId,
            mode: parsedTask.mode,
            project: parsedTask.project,
            goal: parsedTask.goal,
          }
        : null,
    )
    setSending(true)
    setReceived(false)
    setStreamingText('')
    debugReasoningRef.current = ''
    setDebugReasoning('')
    savedAgenda.current = []
    setStreamingSteps([])
    setStreamingPhase('thinking')
    livePartsRef.current = []
    setLiveParts([])
    activeRequestRef.current = requestId
    quickTaskActiveRef.current = Boolean(quickTaskIntent)
    const replaceId = options?.replaceAssistantId
    const replyIndex = replaceId ? messages.findIndex(m => m.id === replaceId) : -1
    const parent = messages.slice(0, replyIndex).reverse().find(m => m.role === 'user' && !m.steered)
    const prior = replaceId && parent ? messages.slice(0, messages.indexOf(parent)) : messages
    const deliveryId = options?.queuedId ?? userMsg.id
    // Ending generation does not undo completed phone writes. Only report
    // receipts from this request, never offer to rerun the whole message.
    const keepReceipts = (steps: WhaleNativeChatStep[] | undefined, stopped: boolean) => {
      const saved = [...savedAgenda.current, ...(steps ?? []).filter(agendaTarget)]
      if (!saved.length) return false
      const text = stopped
        ? (en ? 'Reply stopped. These items were saved.' : '已停止回复，下面的事项已保存。')
        : (en ? 'The reply was interrupted. These items were saved.' : '回复中断了，下面的事项已保存。')
      const receipts = [...new Map(saved.map(step => [step.detail, step])).values()]
      updateSessionMessages(targetSessionId, prev => [
        ...prev.map(m => m.id === deliveryId ? { ...m, local: true, delivery: undefined } : m),
        { id: `a-${Date.now()}`, role: 'assistant', local: true, text, turnId: requestId, steps: receipts },
      ])
      return true
    }
    try {
      const previousTurn = turnIndexRef.current[targetSessionId] ?? currentSession.modelTurn ?? null
      const nativeHistory = buildNativeHistoryRequest(prior, replaceId ? null : previousTurn)
      const thinkingEffort = explicitThinkingEffort()
      const result = await bridge.whaleNativeChat({
        message: quickTaskIntent ? quickTaskIntent.command : text,
        history: !isProject && !quickTaskIntent && nativeHistory.sendHistory ? nativeHistory.history : undefined,
        sessionId: replaceId ? requestId : targetSessionId,
        requestId,
        images: attachedImages.length > 0 ? attachedImages : undefined,
        clientTurnIndex: nativeHistory.clientTurnIndex,
        rebuildHistory: !replaceId && currentSession.rebuildHistory,
        lastAssistantTurnId: nativeHistory.lastAssistantTurnId,
        ...(thinkingEffort ? { thinkingEffort } : {}),
      })
      if (result.steps?.some(step => step.ok && (step.tool === 'whale_reminder_set' ||
        step.tool === 'whale_secretary_add' || step.tool === 'whale_secretary_complete' || step.tool === 'whale_secretary_delete'))) {
        invalidateDayBook(bridge)
      }
      if (activeRequestRef.current !== requestId) return
      if (result.cancelled && keepReceipts(result.steps, true)) return
      const delegated = result.mode === 'entrust'
      if (!isProject && !quickTaskIntent && !delegated && !result.cancelled && !replaceId) {
        turnIndexRef.current[targetSessionId] = nativeHistory.clientTurnIndex
      }
      const replyId = `a-${Date.now()}`
      const parts = applyApprovalStates(
        finalizeTurn(delegated ? [] : livePartsRef.current, result.reply, delegated ? [] : result.steps, `page-${replyId}`),
        result.approvals ?? [],
      )
      const pagePart = parts.find(part => part.kind === 'page')
      if (pagePart && pagePart.kind === 'page' && result.reply.trim().length >= 900) {
        try {
          const stored = window.localStorage.getItem('whale.reportPages.v1')
          const pages = stored ? JSON.parse(stored) as Record<string, { title: string; body: string }> : {}
          pages[pagePart.pageId] = { title: pagePart.title, body: result.reply.trim() }
          const keys = Object.keys(pages)
          if (keys.length > 24) {
            for (const staleKey of keys.slice(0, keys.length - 24)) delete pages[staleKey]
          }
          window.localStorage.setItem('whale.reportPages.v1', JSON.stringify(pages))
        } catch { /* ignore quota */ }
      }
      const reply: WhaleChatMessage = {
          id: replyId,
          role: 'assistant',
          text: messagePlainText(parts) || result.reply,
          modelText: result.reply,
          local: isProject || delegated || Boolean(quickTaskIntent) || result.cancelled || undefined,
          turnId: requestId,
          parts,
          steps: quickTaskIntent || delegated ? undefined : result.steps,
          sources: result.sources?.length ? sourceLinks(result.sources) : undefined,
          model: result.model,
          elapsedMs: result.elapsedMs,
          compressionRatio: result.compressionRatio,
          savedChars: result.savedChars,
          cacheHitRatio: result.cacheHitRatio,
          prefixFresh: result.prefixFresh,
          suggestions: result.mode === 'entrust' ? result.suggestions : chipsOnDemand(result.suggestions, result.reply),
      }
      if (replaceId) {
        if (!result.cancelled && result.reply.trim()) {
          delete turnIndexRef.current[targetSessionId]
          setSessions(old => old.map(s => s.id !== targetSessionId ? s : { ...s, modelTurn: undefined, rebuildHistory: true,
            updatedAt: Date.now(), messages: s.messages.map(m => m.id !== replaceId ? m : m.error ? reply : alternate(m, reply)) }))
        }
      } else {
        updateSessionMessages(targetSessionId, prev => [
          ...prev.map(m => m.id !== deliveryId ? m : { ...m, delivery: result.cancelled ? 'cancelled' as const : undefined, local: m.local || delegated || !!result.cancelled }),
          reply,
        ], undefined, isProject || delegated || Boolean(quickTaskIntent) || result.cancelled ? undefined : nativeHistory.clientTurnIndex)
      }
      if (!isProject && !quickTaskIntent && !delegated && !replaceId && !result.cancelled && result.reply.trim()) {
        void bridge.companionDashboard?.({
          operation: 'sharedChatAppend',
          userText: displayText,
          assistantText: result.reply,
          source: 'app',
          sessionId: targetSessionId,
        }).catch(() => {})
      }
    } catch (error) {
      if (activeRequestRef.current !== requestId) return
      const reason = error instanceof Error ? error.message : String(error)
      const friendly = friendlyError(reason)
      if (keepReceipts(undefined, false)) return
      if (replaceId) { setUploadNotice(friendly.text); return }
      updateSessionMessages(targetSessionId, prev => [
        ...prev.map(m => m.id === deliveryId ? { ...m, local: true, delivery: 'failed' as const } : m),
        {
          id: `e-${Date.now()}`, local: true,
          role: 'assistant',
          text: friendly.text,
          turnId: requestId,
          parts: [{ kind: 'final', text: friendly.text }],
          error: true,
        },
      ])
    } finally {
      if (replaceId) void bridge.whaleNativeChat({ message: '', sessionId: requestId, resetSession: true }).catch(() => undefined)
      if (activeRequestRef.current === requestId) {
        resetStreamFrameRef.current?.()
        activeRequestRef.current = null
        quickTaskActiveRef.current = false
        livePartsRef.current = []
        setLiveParts([])
        setStreamingText('')
        debugReasoningRef.current = ''
        setDebugReasoning('')
        savedAgenda.current = []
        setStreamingSteps([])
        setStreamingPhase('')
        setSending(false)
        setProjectRunning(false)
        setActiveTask(null)
        setActiveSteerIds([])
      }
    }
  }

  const copyReply = (id: string, text: string): void => {
    void copyTextToClipboard(text).then(ok => {
      if (!ok) return
      setCopiedId(id)
      window.setTimeout(() => setCopiedId(current => (current === id ? null : current)), 1500)
    })
  }

  const handleCodeCopyClick = (event: React.MouseEvent<HTMLElement>): void => {
    const target = event.target as HTMLElement | null
    const copyBtn = target?.closest?.('.whale-code-copy-btn') as HTMLButtonElement | null
    if (!copyBtn) return
    const rawCode = decodeURIComponent(copyBtn.getAttribute('data-code') || '')
    if (!rawCode) return
    void copyTextToClipboard(rawCode).then(ok => {
      if (!ok) return
      copyBtn.textContent = t('已复制')
      window.setTimeout(() => { copyBtn.textContent = t('复制代码') }, 1400)
    })
  }


  sendTextRef.current = sendText
  const dispatchRef = useRef(sendText)
  dispatchRef.current = sendText
  useEffect(() => {
    const head = followUps[0]
    if (sending || activeRequestRef.current || !head?.ready || head.sessionId !== currentSession.id) return
    setFollowUps(old => old.filter(item => item !== head))
    const msg = head.message
    void dispatchRef.current(msg.submitText ?? msg.text, msg.images ?? [], {
      skipAppendUser: true, queuedId: msg.id,
    })
  }, [sending, followUps, currentSession.id])

  const voiceGeneration = useRef(0)
  const recordingSession = useRef('')
  const currentDraft = useRef(false)
  const hasDraft = !!input.trim() || !!pendingImages.length || !!pendingFiles.length
  currentDraft.current = hasDraft || sending
  const showCommands = slashOpen && (moreCommands || input === '/')
  const voiceOnly = (recording || transcribing || (!hasDraft && !sending))
  const openTask = useCallback((source: string, form?: TaskForm) => {
    setSlashOpen(false)
    const resume = connectingTask.current
    if (!form && resume?.session === currentSession.id && (!source || source === resume.source)) {
      setTaskPrefill(resume.form)
      taskSource.current = resume.source
    } else {
      setTaskPrefill(form ?? {
        mode: 'background', project: DEFAULT_TASK_PROJECT, clockRoute: '',
        goal: /^[/／]/.test(source) ? '' : source,
      })
      taskSource.current = source
    }
    connectingTask.current = null
    setTaskSheetOpen(true)
  }, [currentSession.id])
  const openWorker = workers.open
  const editWorker = useCallback((goal: string) => {
    openWorker(null)
    openTask('', { mode: 'background', project: DEFAULT_TASK_PROJECT, clockRoute: '', goal })
  }, [openWorker, openTask])
  useEffect(() => {
    if (connected && isVisible && !anyOverlayOpen && !locked && connectingTask.current?.session === currentSession.id) openTask('')
  }, [connected, isVisible, currentSession.id, anyOverlayOpen, locked, openTask])
  const taskButton = <button
    type="button"
    className="whale-assist-pill"
    title={t('发起任务')}
    aria-expanded={taskSheetOpen}
    disabled={sending || projectRunning}
    onClick={() => openTask(input.trim(), parseTaskCommand(input) ?? undefined)}
  >
    <CircleCheckBig size={18} aria-hidden="true"/>
    <span>{t('任务')}</span>
  </button>
  // A hidden chat remains mounted to receive replies. It must never keep the microphone.
  useEffect(() => {
    const cancel = () => {
      voiceGeneration.current++
      if (recordingSession.current) {
        recordingSession.current = ''
        void bridge.cancelVoiceRecording?.().catch(() => {})
      }
      setVoiceNote('')
      setRecording(false)
      setTranscribing(false)
    }
    const onVisibility = () => { if (document.hidden) cancel() }
    document.addEventListener('visibilitychange', onVisibility)
    return () => { document.removeEventListener('visibilitychange', onVisibility); cancel() }
  }, [bridge, isVisible, activeId])
  useEffect(() => {
    setVoicePartial('')
    if (!recording || !bridge.getVoiceConfig) return
    let active = true
    let pending = false
    const refresh = async () => {
      if (pending || !active) return
      pending = true
      try {
        const config = await bridge.getVoiceConfig?.()
        if (active && config?.asrEngine === 'tinyasr') setVoicePartial(config.partialText ?? '')
      } catch { /* Preview is optional; final transcription is independent. */ }
      finally { pending = false }
    }
    const timer = window.setInterval(() => { void refresh() }, 300)
    void refresh()
    return () => { active = false; window.clearInterval(timer) }
  }, [recording, bridge])
  const toggleVoiceRecord = async (): Promise<void> => {
    if (transcribing || !isVisible || document.hidden || (recordingSession.current && !recording)) return
    const generation = ++voiceGeneration.current
    const current = () => generation === voiceGeneration.current
    if (recording) {
      setRecording(false)
      setTranscribing(true)
      setVoiceNote('__transcribing__')
      let transcribed = ''
      try {
        const res = await bridge.stopVoiceRecording?.()
        if (!current()) return
        if (res?.ok && res.text?.trim()) {
          setVoiceNote('')
          transcribed = res.text.trim()
        } else {
          setVoiceNote(res?.error || (en ? 'I couldn’t hear you. Please try again.' : '没听清，再试一次或改用打字吧。'))
        }
      } catch (err) {
        if (current()) setVoiceNote(err instanceof Error ? err.message : t('语音识别失败'))
      } finally {
        if (current()) {
          recordingSession.current = ''
          setTranscribing(false)
        }
      }
      if (transcribed && current()) {
        const action = !currentDraft.current && (localDraft(transcribed, Date.now()) || quickAction(transcribed, en))
        if (action || reviewVoice || currentDraft.current || !connected) {
          setInput(previous => [previous, transcribed].filter(Boolean).join('\n'))
          setVoiceNote(action ? '' : en ? 'Added to your draft. Review it before sending.' : '已加入草稿，检查后再发送。')
          if (!action) inputRef.current?.focus()
        } else void sendText(transcribed)
      }
      return
    }
    if (!bridge.startVoiceRecording) {
      setVoiceNote(t('当前环境不支持原生录音，请在 Android 客户端中使用'))
      return
    }
    recordingSession.current = activeId
    setStartingVoice(true)
    void bridge.stopVoiceSpeaking?.().catch(() => {})
    try {
      if (bridge.requestRecordAudioPermission) {
        const perm = await bridge.requestRecordAudioPermission()
        if (!current()) return
        if (!perm?.granted) {
          recordingSession.current = ''
          setVoiceNote(t('请先授予麦克风权限后再使用语音输入'))
          return
        }
      }
      const res = await bridge.startVoiceRecording()
      if (!current()) {
        if (!recordingSession.current && res.ok) void bridge.cancelVoiceRecording?.().catch(() => {})
        return
      }
      if (res.ok) {
        setRecording(true)
        setVoiceNote('__recording__')
      } else {
        recordingSession.current = ''
        setVoiceNote(res.error || t('无法启动录音，请先授予麦克风权限'))
      }
    } catch (err) {
      if (!current()) return
      recordingSession.current = ''
      setVoiceNote(err instanceof Error ? err.message : t('无法启动录音'))
    } finally { setStartingVoice(false) }
  }

  useEffect(() => {
    if (!sending) {
      setWaitElapsedSec(0)
      return
    }
    const t0 = Date.now()
    const secTimer = window.setInterval(() => {
      setWaitElapsedSec(Math.floor((Date.now() - t0) / 1000))
    }, 500)
    return () => {
      window.clearInterval(secTimer)
    }
  }, [sending])

  // A navigation request is consumed once, including if the chat bundle loads late.
  const voiceAction = useRef(toggleVoiceRecord)
  voiceAction.current = toggleVoiceRecord
  const openPanel = useCallback((panel: QuickPanel, source = '') => {
    setSlashOpen(false)
    inputRef.current?.blur()
    if (panel === 'guide' || panel === 'study') {
      setGuideOpen(panel === 'study' ? 'study' : true)
    } else if (panel === 'task') {
      openTask(source)
    } else {
      const title = source.length <= (panel === 'note' ? 4000 : panel === 'todo' ? 140 : 200) ? source : ''
      const draft: LocalDraft = panel === 'note' || panel === 'todo' ? { panel, title }
        : { panel: 'remind', title, at: Date.now() + 1_800_000, repeat: panel === 'routine' ? 'daily' : undefined }
      setReview({ draft, source: title, session: currentSession.id })
    }
  }, [currentSession.id, openTask])
  const wasRunning = useRef(false)
  useEffect(() => {
    if (wasRunning.current === sending) return
    wasRunning.current = sending
    onActivity?.(sending)
  }, [sending, onActivity])
  useEffect(() => {
    if (!request || !isVisible || consumedRequest.current === request) return
    consumedRequest.current = request
    onRequestConsumed?.()
    if (request.panel) {
      if (anyOverlayOpen || locked) {
        setUploadNotice(en ? 'Finish the current action first.' : '请先完成当前操作。')
      } else if (request.panel === 'task' && request.draft) editWorker(request.draft)
      else openPanel(request.panel)
      return
    }
    if (request.session && request.session !== currentSession.id) {
      if (locked || !sessions.some(item => item.id === request.session && !item.trashed)) {
        setUploadNotice(locked ? (en ? 'Finish this reply before switching conversations.' : '这条回复结束后再切换对话，进度会保留。')
          : (en ? 'This conversation is no longer available.' : '本机已找不到这段对话。'))
        return
      }
      activeSessionIdRef.current = request.session
      setActiveId(request.session)
    }
    focusOnErrand(request.errand)
    if (request.submit) {
      if (currentDraft.current || recording || transcribing || projectRunning || sending || activeRequestRef.current) {
        setInput(previous => [previous, request.submit].filter(Boolean).join('\n'))
        setUploadNotice(en ? 'Added to your draft for review.' : '已放进草稿，检查后再发送。')
      } else void sendTextRef.current(request.submit)
      return
    }
    if (request.draft) setInput(prev => [prev, request.draft].filter(Boolean).join('\n'))
    if (request.focus || request.draft) inputRef.current?.focus()
    if (request.voice && !recording && !transcribing) void voiceAction.current()
  }, [request, isVisible, currentSession.id, en, sessions, locked, onRequestConsumed, recording, transcribing, sending, setInput, projectRunning, anyOverlayOpen, openPanel, editWorker])
  const workStatus = useMemo(() => {
    const approvalPending = liveParts.some(part =>
      part.kind === 'card' && part.card.type === 'approval' && (!part.card.state || part.card.state === 'pending'),
    )
    const latestStep = streamingSteps[streamingSteps.length - 1]
    const label = workStatusLabel({ phase: streamingPhase, tool: latestStep?.tool, approvalPending })
    const detail = workStatusDetail({
      phase: streamingPhase,
      stepLabel: latestStep?.label,
      stepCount: streamingSteps.length,
      approvalPending,
    })
    const category = workStatusCategory({ phase: streamingPhase, phrase: label })
    return { label, detail, category }
  }, [liveParts, streamingPhase, streamingSteps])

  const renderReceiptIcon = (kind: ActionReceipt['kind']) => {
    if (style !== 'simple') {
      if (kind === 'secretary') return <CuteIcon name="notifications" size={18} />
      if (kind === 'knowledge') return <CuteIcon name="memory" size={18} />
      if (kind === 'memory') return <CuteIcon name="assistant" size={18} />
      return <CuteIcon name="workshop" size={18} />
    }
    if (kind === 'secretary') return <BellRing size={14} aria-hidden="true" />
    if (kind === 'knowledge') return <BookmarkCheck size={14} aria-hidden="true" />
    if (kind === 'memory') return <Brain size={14} aria-hidden="true" />
    if (kind === 'file') return <FileText size={14} aria-hidden="true" />
    return <Hammer size={14} aria-hidden="true" />
  }

  const greeting = messages.length === 0 && !sending && !projectRunning
  const checking = checkingModel && !local.shortcut && !local.draft && !sending
  const submitComposer = () => {
    if (local.busy || savingLocal || checking) return
    if (local.shortcut) {
      inputRef.current?.blur()
      if ('lookup' in local.shortcut && local.shortcut.lookup) {
        setGuideOpen({ lookup: local.shortcut.lookup, source: input.trim() })
        return
      }
      setInput('')
      if ('view' in local.shortcut) onNavigate(local.shortcut.view)
      else openPanel(local.shortcut.panel)
    } else if (local.draft) void local.save()
    else void sendText(input, undefined, { composer: true })
  }
  const openLabel = local.shortcut && 'view' in local.shortcut ? (en ? 'View' : '查看') : (en ? 'Open' : '打开')
  const saveLabel = local.draft?.panel === 'todo' ? (en ? 'Save to-do' : '保存待办')
    : local.draft?.panel === 'note' ? (en ? 'Save note' : '保存笔记') : (en ? 'Save reminder' : '保存提醒')
  const recentChat = useMemo(() => {
    if (!greeting) return
    let recent: { id: string; title: string; updatedAt: number } | undefined
    for (const session of sessions) {
      if (session.trashed || session.archived || (recent && recent.updatedAt >= session.updatedAt)) continue
      const first = session.messages.find(item => item.role === 'user')
      if (!first) continue // A reminder can arrive in an otherwise empty conversation.
      const title = session.title.trim()
      const generic = !title || ['新对话', 'New chat', 'New conversation'].includes(title)
      const label = generic ? first.text.trim().replace(/\s+/g, ' ').slice(0, 80) : title
      if (label) recent = { id: session.id, title: label, updatedAt: session.updatedAt }
    }
    return recent
  }, [greeting, sessions])
  const resumeFromHome = useCallback((session: string, errand?: string) => {
    if (locked) return
    if (!sessions.some(item => item.id === session && !item.trashed)) {
      onNavigate('assistant-progress')
      return
    }
    focusOnErrand(errand)
    setActiveId(session)
    setSlashOpen(false)
  }, [locked, sessions, onNavigate])
  const prepareLocal = useCallback((panel: 'remind' | 'note' | 'routine') =>
    openPanel(panel, inputRef.current?.value.trim()), [openPanel])
  const prepareGuide = useCallback(() => openPanel('guide'), [openPanel])
  const openNotifications = useCallback((permission: boolean) => {
    if (notifications) notifications(permission)
    else onNavigate('reminders')
  }, [notifications, onNavigate])

  return (
    <section className="whale-chat-screen" data-greeting={greeting} aria-label={t('鲸鱼助手对话')}>
      {isVisible && guideOpen && <Sheet title={guideOpen === 'study' ? (en ? 'Baicizhan' : '百词斩背词') : (en ? 'On screen' : '随行控屏')} manageBack={false} onClose={() => setGuideOpen(false)}>
        <GuideSetup bridge={bridge} onNavigate={onNavigate} study={guideOpen === 'study'}
          lookup={typeof guideOpen === 'object' ? guideOpen.lookup : undefined}
          started={() => {
            if (typeof guideOpen === 'object') setInput(previous => previous.trim() === guideOpen.source ? '' : previous)
          }}
          onClose={() => {
          if (guideOpen === 'study' && studyRequest(input)) setInput('')
          setGuideOpen(false)
        }}/>
      </Sheet>}
      {isVisible && review && review.session === currentSession.id && <ChatLocalReview bridge={bridge}
        draft={review.draft} onBusy={setSavingLocal} onClose={() => setReview(null)}
        notifications={notifications ?? (() => onNavigate('reminders'))}
        saved={receipt => {
          dismissAfterSave.current = true
          setInput(previous => previous.trim() === review.source ? '' : previous)
          setReview(null)
          local.publish(receipt)
        }}/>}
      <header className="whale-chat-header is-minimal">
        <button className="whale-chat-brand" type="button" aria-haspopup="dialog" aria-expanded={detailsOpen}
          aria-label={en ? 'About Whale and usage' : '关于小鲸与用量'} onClick={() => { setSlashOpen(false); setDetailsOpen(true) }}>
          <img src={activeAvatar} alt="" className="whale-chat-brand-avatar" />
          <span className="whale-chat-brand-name">{style === 'simple' ? (en ? 'Whale' : '小鲸') : isPhantom ? t('怪盗团') : t('鲸鱼娘')}</span>
        </button>
        <div className="whale-chat-shortcuts" aria-label={t('常用功能入口')}>
          <button
            type="button"
            className={`whale-icon-chip${workspaceOpen ? ' is-active' : ''}`}
            title={t('AI 工作目录')}
            aria-label={t('AI 工作目录')}
            onClick={() => { setSlashOpen(false); setWorkspaceOpen(true) }}
          >
            {style !== 'simple' ? <CuteIcon name="workspace" size={20} /> : <FolderOpen size={17} />}
          </button>
          <button
            type="button"
            className={`whale-icon-chip${sessionsOpen ? ' is-active' : ''}`}
            title={t('会话列表')}
            aria-label={t('会话列表')}
            aria-expanded={sessionsOpen}
            onClick={() => { setDeleting(''); setManaging(false); setSessionsOpen(open => !open) }}
          >
            {style !== 'simple' ? <CuteIcon name="chat" size={21} /> : <MessagesSquare size={17} />}
          </button>
          <button
            type="button"
            className="whale-icon-chip chat-new-session"
            title={t('新对话')}
            aria-label={t('新对话')}
            disabled={locked} onClick={() => { setSlashOpen(false); startNewSession() }}
          >
            {style !== 'simple' ? <CuteIcon name="new-chat" size={21} /> : <MessageSquarePlus size={17} />}
          </button>
        </div>
      </header>
      {isVisible && detailsOpen && <ChatDetails bridge={bridge} close={() => setDetailsOpen(false)} onName={setNickname}/>}

      {activeWorkers.length > 0 && <div className="job-strip">
        <WorkerRow compact item={activeWorkers[0]} onOpen={() => workers.open(activeWorkers[0])}/>
        {activeWorkers.length > 1 && <button type="button" className="job-count"
          aria-label={en ? 'View all tasks' : '查看全部任务'} onClick={() => onNavigate('assistant-workers')}>
          +{activeWorkers.length - 1}
        </button>}
      </div>}
      {isVisible && workers.selected && <WorkerDetail bridge={bridge} initial={workers.selected}
        drafts={workers.drafts} onClose={() => workers.open(null)} changed={workers.changed} onBusy={setStartingTask} onEdit={editWorker}/>}

      {pickerOpen && (
        <ContextPicker
          sessions={sessions.filter(s => !s.trashed)}
          activeId={currentSession.id}
          onClose={() => setPickerOpen(false)}
          onInsert={items => {
            setInput(previous => appendExcerpts(previous === '/' ? '' : previous, items))
            setPickerOpen(false)
            requestAnimationFrame(() => {
              const el = inputRef.current
              if (!el) return
              el.focus()
              el.setSelectionRange(el.value.length, el.value.length)
              el.scrollTop = el.scrollHeight
            })
          }}
        />
      )}

      {isVisible && sessionsOpen && (
        <Sheet title={en ? 'Chat history' : '历史对话'} onClose={() => setSessionsOpen(false)} manageBack={false}>
        <aside className="tide-conversations" aria-label={t('本地会话管理')}>
          <div className="whale-sessions-head">
            <input className="archive-search" type="search" placeholder={t('搜索标题或消息')} aria-label={t('搜索标题或消息')}
              value={query} onChange={event => setQuery(event.target.value)} />
            <button type="button" aria-expanded={managing} onClick={() => {
              setRenamingId(null)
              setDeleting('')
              setTab('chats')
              setManaging(!managing)
            }}>
              {managing ? (en ? 'Done' : '完成') : (en ? 'Manage' : '管理')}
            </button>
          </div>
          {managing && <>
            <div className="chat-controls">
              <button type="button" className="whale-session-new-btn" disabled={locked} onClick={startNewSession}>
                <MessageSquarePlus size={15} aria-hidden="true"/>{t('新建会话')}
              </button>
              <button type="button" aria-label={t('引用历史消息')} onClick={openPicker}>
                <Search size={16} aria-hidden="true"/>{en ? 'Quote' : '引用历史'}
              </button>
              <button onClick={() => { setSessionsOpen(false); onNavigate('files') }}>{t('文件')}</button>
            </div>
            <div className="chat-controls">
              <button aria-pressed={tab === 'chats'} onClick={() => setTab('chats')}>{t('对话')}</button>
              <button aria-pressed={tab === 'archive'} onClick={() => setTab('archive')}>{t('归档')}</button>
              <button aria-pressed={tab === 'results'} onClick={() => setTab('results')}>{t('成果与收藏')}</button>
              <button aria-pressed={tab === 'trash'} onClick={() => setTab('trash')}>{t('回收站')}</button>
            </div>
          </>}
          {locked && <small>{t('请先结束当前操作再切换会话')}</small>}
          <ul className="whale-sessions-list">
            {tab === 'results' ? matching.flatMap(session => session.messages.map((m,index) => ({m,index,session})))
              .filter(({m}) => (m.favorite || m.files?.length || m.images?.length || m.parts?.some(p => p.kind === 'attachment' || p.kind === 'page') ||
                extractActionReceipts(m.steps).some(r => r.kind === 'file')) && m.text.toLowerCase().includes(query.trim().toLowerCase()))
              .map(({m,index,session}) => <li key={session.id + m.id}>
                <button className="whale-session-select" disabled={locked} onClick={() => focusMessage(session,index)}>
                  <span>{m.favorite ? '★ ' : '▤ '}{m.text.slice(0,80)}</span><small>{session.title.slice(0,8)}</small>
                </button></li>) : matching.map(session => {
              const active = session.id === currentSession.id
              const saved = drafts[session.id]
              const hasDraft = saved?.text.trim() || saved?.images.length || saved?.files.length
              const generic = !session.title.trim() || ['新对话', 'New chat', 'New conversation'].includes(session.title)
              const term = query.trim().toLowerCase()
              const hit = term ? session.messages.findIndex(m => m.text.toLowerCase().includes(term)) : -1
              const content = session.messages[hit]?.text
              const cursor = content?.toLowerCase().indexOf(term) ?? -1
              const excerpt = cursor < 0 ? '' : content.slice(Math.max(0, cursor - 8), cursor + term.length + 32)
                .replace(/^[#*>\s]+/, '').replace(/\s+/g, ' ')
              const snippet = generic ? (session.messages.find(m => m.role === 'user') ?? session.messages[0])?.text
                .slice(0, 100).trim().split('\n')[0].replace(/^[#*>\s]+/, '') : undefined
              return (
                <li key={session.id} className={active ? 'is-active' : ''}>
                  {deleting === session.id ? <div className="chat-controls">
                    <span>{t('永久删除此会话？')}</span>
                    <button onClick={() => setDeleting('')}>{t('取消')}</button>
                    <button disabled={locked} onClick={() => deleteSession(session.id)}>{t('确认删除')}</button>
                  </div> : session.trashed ? <div className="chat-controls">
                    <span>{session.title.slice(0,14)}</span>
                    <button onClick={() => setSessions(old => old.map(s => s.id === session.id ? {...s, trashed:false, archived:false} : s))}>{t('恢复会话')}</button>
                    <button disabled={locked} onClick={() => setDeleting(session.id)}>{t('永久删除')}</button>
                  </div> : renamingId === session.id ? (
                    <form
                      className="whale-session-rename"
                      onSubmit={event => {
                        event.preventDefault()
                        commitRename(session.id)
                      }}
                    >
                      <input
                        type="text"
                        value={renameDraft}
                        aria-label={t('输入会话名称')}
                        autoFocus
                        onChange={event => setRenameDraft(event.target.value)}
                        onBlur={() => commitRename(session.id)}
                      />
                    </form>
                  ) : (
                    <>
                      <button
                        type="button"
                        className="whale-session-select"
                        disabled={locked}
                        onClick={() => focusMessage(session, hit)}
                      >
                        <span className="tide-session-title">{session.pinned && '★ '}{excerpt || snippet || session.title || t('新对话')}</span>
                        <small>{hasDraft ? t('草稿') + ' · ' : ''}{session.messages.length} {t('条')}</small>
                      </button>
                      {managing && <div className="tide-conversation-actions">
                      <button
                        type="button"
                        className="whale-session-action"
                        aria-label={t('重命名会话')}
                        title={t('重命名会话')}
                        onClick={() => {
                          setRenamingId(session.id)
                          setRenameDraft(session.title)
                        }}
                      >
                        <Pencil size={13} />
                      </button>
                      <button className="whale-session-action" aria-label={session.pinned ? t('取消置顶') : t('置顶')}
                        onClick={() => setSessions(old => old.map(s => s.id === session.id ? { ...s, pinned: !s.pinned } : s))}>☆</button>
                      <button className="whale-session-action" aria-label={session.archived ? t('恢复会话') : t('归档')}
                        onClick={() => setSessions(old => old.map(s => s.id === session.id ? { ...s, archived: !s.archived } : s))}>
                        {session.archived ? '↶' : '↓'}</button>
                      <button
                        type="button"
                        className="whale-session-action"
                        aria-label={t('删除会话')}
                        title={t('删除会话')}
                        disabled={locked}
                        onClick={() => {
                          const remaining = sessions.find(s => !s.trashed && !s.archived && s.id !== session.id)
                          const fresh = remaining ?? createSession()
                          if (activeId === session.id) setActiveId(fresh.id)
                          setSessions(old => [...(!remaining ? [fresh] : []), ...old.map(s => s.id === session.id ? {...s, trashed:true} : s)])
                          setTab('trash')
                          setQuery('')
                        }}
                      >
                        <Trash2 size={15} />
                      </button>
                      </div>}
                    </>
                  )}
                </li>
              )
            })}
          </ul>
        </aside>
        </Sheet>
      )}

      {historyError && <button role="alert" className="chat-warning" onClick={flushSessionsToStorage}>{t('记录尚未保存，请检查空间并点此重试')}</button>}
      {preview && <div className="image-lightbox" role="dialog" aria-label={t('查看原图')}>
        <button onClick={() => setPreview('')}>{t('关闭')}</button>
        <img src={preview} alt={t('图片预览')} onClick={event => event.currentTarget.classList.toggle('zoom')} />
      </div>}
      <div
        className="whale-chat-stream"
        ref={reader.list}
        {...reader.scroll}
        onClick={handleCodeCopyClick}
      >
        {begin > 0 && <button type="button" className="chat-older" onClick={reader.earlier}>{t('查看更早消息')}</button>}
        {settledMessages.length === 0 ? (
          isVisible && greeting && <ChatWelcome activeAvatar={activeAvatar} name={nickname} bridge={bridge}
            onNavigate={onNavigate} onLocal={prepareLocal} onResume={resumeFromHome} locked={locked}
            shortcutsOpen={slashOpen} recent={sessionsOpen ? undefined : recentChat}
            notify={openNotifications} onGuide={prepareGuide}
            onPrepare={hasDraft ? undefined : text => void sendText(text, [], {})}/>
        ) : (
          settledMessages.map(msg => {
            if (msg.local && msg.role === 'assistant' && typeof msg.reminderKey === 'string') {
              return <ReminderNotice key={msg.id} id={msg.id} itemKey={msg.reminderKey} text={msg.text}
                open={openAgenda ?? (() => onNavigate('agenda'))}/>
            }
            const msgIdx = messages.indexOf(msg, begin)
            const editions = msg.variants
            const cardOnly = msg.role === 'assistant' && approvalOnly(msg.parts) && !editions
            const choose = (step: number) => {
              delete turnIndexRef.current[currentSession.id]
              setSessions(old => old.map(s => s.id !== currentSession.id ? s : { ...s, modelTurn: undefined, rebuildHistory: true,
                messages: s.messages.map(m => m.id === msg.id ? selectAnswer(m, step) : m) }))
            }
            const receipts = msg.role === 'assistant' && !msg.error
              ? extractActionReceipts(msg.steps, msg.sources?.length === 1 && msg.sources[0].kind === 'knowledge') : []
            const prevUserMsg = msg.role === 'assistant' && msg.turnId
              ? userByTurnId.get(msg.turnId)
              : undefined
            const taskReceipt = msg.role === 'assistant' && prevUserMsg
              ? parseTaskOutcome(
                  prevUserMsg.submitText ?? prevUserMsg.text,
                  msg.modelText ?? msg.text,
                  {
                    cancelled: Boolean(
                      msg.local && /^(?:已停止|任务已停止|执行未完成\s*·\s*已停止)/.test(msg.text.trim()),
                    ),
                    error: Boolean(msg.error),
                  },
                )
              : null
            return (
              <article key={msg.id} tabIndex={-1} id={'chat-' + msg.id}
                onContextMenu={e => { if (!cardOnly && !window.getSelection()?.toString()) { e.preventDefault(); setActions(msg.id) } }}
                className={`whale-msg whale-msg-${msg.role}${msg.error ? ' is-error' : ''}${sending && activeSteerIds.includes(msg.id) ? ' is-steered-live' : ''}`}>

                {msg.role === 'assistant' && !msg.error ? (
                  <div className="whale-msg-row">
                    <img src={activeAvatar} alt="" width={30} height={30} className="whale-msg-inline-avatar" />
                    <div className="whale-msg-col">
                      {msg.parts && msg.parts.length > 0 ? (
                        <div className="whale-msg-bubble-stack">
                          {msg.parts.map((part, index) => renderPartBody(msg, part, index))}
                          {msg.reactions && msg.reactions.length > 0 && (
                            <span className="whale-reaction" aria-label="回应">{msg.reactions.map(item => item.emoji).join(' ')}</span>
                          )}
                        </div>
                      ) : (() => {
                        const extracted = extractCachedWidgets(msg.id, msg.text)
                        return (
                          <>
                            {extracted.cleanMarkdown && (() => {
                              const segments = splitNaturalBubbles(extracted.cleanMarkdown)
                              if (segments.length === 1) {
                                return (
                                  <ChatMarkdown
                                    className="whale-msg-bubble whale-markdown"
                                    text={segments[0]}
                                    />
                                )
                              }
                              return (
                                <div className="whale-msg-bubble-stack">
                                  {segments.map((seg, sIdx) => (
                                    <ChatMarkdown
                                      key={`${msg.id}-seg-${sIdx}`}
                                      className={`whale-msg-bubble whale-markdown${sIdx > 0 ? ' is-follow-bubble' : ''}`}
                                      text={seg}
                                      />
                                  ))}
                                </div>
                              )
                            })()}
                            {extracted.widgets.map((wSpec, wIdx) => (
                              <ChatWidgetCard
                                key={`${msg.id}-w-${wIdx}`}
                                spec={wSpec}
                                storageKey={`${msg.id}-${wIdx}`}
                                onSaveToWorkshop={prompt => { void sendText(prompt) }}
                                onSendAction={prompt => { void sendText(prompt) }}
                              />
                            ))}
                          </>
                        )
                      })()}
                    </div>
                  </div>
                ) : (
                  <div className="whale-msg-bubble">
                    {msg.images && msg.images.length > 0 && (
                      <div className="whale-msg-images">
                        {msg.images.map((src, i) => (
                          <button key={i} className="chat-photo" aria-label={t('图片预览')} onClick={() => setPreview(src)}>
                            <img src={src} alt="" className="whale-msg-thumb" /></button>
                        ))}
                      </div>
                    )}
                    {msg.text}
                    {msg.delivery && msg.delivery !== 'queued' && !(msg.delivery === 'sending' && received) && <small role="status">{
                      msg.delivery === 'unknown' ? t('发送状态未知，请核对后再重发') :
                      msg.delivery === 'cancelled' ? t('已取消') : msg.delivery === 'failed' ? t('发送失败') : t('发送中')
                    }</small>}
                    {followUps.some(item => item.message.id === msg.id && item.ready) && <small role="status">{t("等待发送")}</small>}
                    {msg.role === 'user' && !sending && (
                      <button
                        type="button"
                        className="whale-user-edit-btn"
                        aria-label={t('编辑重发')}
                        title={t('编辑重发')}
                        onClick={() => {
                          updateDraft(() => editableDraft(msg))
                          inputRef.current?.focus()
                        }}
                      >
                        <Pencil size={11} />
                      </button>
                    )}
                    {msg.error && (
                      <div className="whale-receipt-btns" style={{ marginTop: 8 }}>
                        {(msg.text.includes('API Key') || msg.text.includes('模型与密钥')) && (
                          <button
                            type="button"
                            className="whale-receipt-btn is-primary"
                            onClick={() => onNavigate('settings-models')}
                          >
                            {t('前往配置模型与密钥')}
                          </button>
                        )}
                        {(() => {
                          const prevUser = (msgIdx > 0 ? messages.slice(0, msgIdx) : messages).slice().reverse().find(m => m.role === 'user' && !m.steered)
                          return prevUser ? (
                            <button
                              type="button"
                              className="whale-receipt-btn"
                              aria-label={t('重试')}
                              title={t('重试')}
                              disabled={sending}
                              onClick={() => {
                                void sendText(prevUser.submitText ?? prevUser.text, prevUser.images ?? [], {
                                  skipAppendUser: true,
                                  replaceAssistantId: msg.id,
                                })
                              }}
                            >
                              <RotateCcw size={13} aria-hidden="true" />
                              {t('重试')}
                            </button>
                          ) : null
                        })()}
                      </div>
                    )}
                  </div>
                )}
                {receipts.some(r => r.kind === 'file' && r.fileName) && (
                  <div className="whale-wx-media-stack" aria-label={t('文件与图片')}>
                    {receipts.filter(r => r.kind === 'file' && r.fileName).map(receipt => (
                      <ChatMediaCard key={receipt.key} bridge={bridge} fileName={receipt.fileName!} />
                    ))}
                  </div>
                )}
                {msg.role === 'assistant' && !msg.error && msg.steps?.some(step => step.memory?.pending) && isVisible && (
                  <MemoryReview steps={msg.steps} bridge={bridge} manage={() => onNavigate('assistant-memory')}/>
                )}
                {msg.role === 'assistant' && !msg.error && !!msg.sources?.length && isVisible && (
                  <MessageSources sources={msg.sources} bridge={bridge}
                    saved={msg.steps?.some(step => step.ok && step.tool === 'whale_knowledge_save')}/>
                )}
                {msg.role === 'assistant' && !msg.error && !!msg.steps?.length && (
                  <AgendaReceipts steps={msg.steps} open={openAgenda ?? (() => onNavigate('agenda'))}
                    access={isVisible && !sending && !local.draft && !local.receipt && msg.id === messages[messages.length - 1]?.id
                      ? { bridge, notify: openNotifications } : undefined}/>
                )}
                {receipts.some(r => r.kind !== 'file') && (
                  <div className="whale-receipt-list" aria-label={t('操作回执')}>
                    {receipts.filter(r => r.kind !== 'file').map(receipt => (
                      <div key={receipt.key} className="whale-receipt-card">
                        <span className="whale-receipt-title">
                          {renderReceiptIcon(receipt.kind)}
                          {isWorkPhrase(receipt.title) ? localizeWorkLine(receipt.title) : t(receipt.title)}
                        </span>
                        <div className="whale-receipt-btns">
                          {receipt.undoId && (
                            <button
                              type="button"
                              className="whale-receipt-btn"
                              disabled={Boolean(undoneMemoryIds[receipt.undoId])}
                              onClick={() => { void undoMemory(receipt.undoId!, receipt.undoKind) }}
                            >
                              {undoneMemoryIds[receipt.undoId] ? t('已撤销') : t('撤销')}
                            </button>
                          )}
                          {receipt.followUpPrompt && receipt.followUpLabel && (
                            <button
                              type="button"
                              className="whale-receipt-btn"
                              disabled={sending}
                              onClick={() => { void sendText(receipt.followUpPrompt!) }}
                            >
                              {t(receipt.followUpLabel)}
                            </button>
                          )}
                          {receipt.kind === 'file' && receipt.fileName ? (
                            <>
                              <button
                                type="button"
                                className="whale-receipt-btn"
                                onClick={() => {
                                  void bridge.companionDashboard?.({ operation: 'shareExportedFile', fileName: receipt.fileName }).catch(() => {})
                                }}
                              >
                                <Share2 size={12} aria-hidden="true" />
                                {t('分享')}
                              </button>
                              <button
                                type="button"
                                className="whale-receipt-btn is-primary"
                                onClick={() => {
                                  void bridge.companionDashboard?.({ operation: 'openExportedFile', fileName: receipt.fileName }).catch(() => {})
                                }}
                              >
                                <ExternalLink size={12} aria-hidden="true" />
                                {t('打开')}
                              </button>
                            </>
                          ) : (
                            <button
                              type="button"
                              className="whale-receipt-btn is-primary"
                              onClick={() => onNavigate(receipt.view)}
                            >
                              {t(receipt.actionLabel)}
                            </button>
                          )}
                        </div>
                      </div>
                    ))}
                  </div>
                )}
                {taskReceipt && prevUserMsg && (
                  <div className="whale-task-receipt-card" aria-label={t('任务执行回执')}>
                    <div className="whale-task-receipt-head">
                      <span className={`whale-task-badge is-${taskReceipt.status}`}>
                        {taskReceipt.status === 'verified'
                          ? t('已验证')
                          : taskReceipt.status === 'partial'
                            ? t('部分完成')
                            : taskReceipt.status === 'cancelled'
                              ? t('已停止')
                              : taskReceipt.status === 'neutral'
                                ? t('推演回复')
                                : t('未完成')}
                      </span>
                      <strong>
                        {taskReceipt.mode === 'execute' ? t('自主执行') : t('项目推演')} · {taskReceipt.project}
                      </strong>
                    </div>
                    {taskReceipt.suggestion && (
                      <p className="whale-task-receipt-suggestion">{t(taskReceipt.suggestion)}</p>
                    )}
                    <div className="whale-task-receipt-actions">
                      <button
                        type="button"
                        className="whale-receipt-btn"
                        disabled={sending}
                        onClick={() => {
                          const parsed = parseTaskCommand(prevUserMsg.submitText ?? prevUserMsg.text)
                          if (!parsed) return
                          openTask('', parsed)
                        }}
                      >
                        {taskReceipt.status === 'verified' || taskReceipt.status === 'neutral'
                          ? t('再次编辑')
                          : t('编辑后重试')}
                      </button>
                    </div>
                  </div>
                )}
                {msg.role === 'assistant' && !msg.error && msg.steps && msg.steps.length > (cardOnly ? 1 : 0) && (
                  <details className="whale-steps-details">
                    <summary>
                      {en && msg.steps.length === 1 ? '1 step' : t('{0} 步操作', msg.steps.length)}{typeof msg.elapsedMs === 'number' && msg.elapsedMs > 0 ? ` · ${(msg.elapsedMs / 1000).toFixed(1)}s` : ''}
                    </summary>
                    <ul className="whale-steps-list">
                      {msg.steps.map((st, sIdx) => (
                        <li key={`${msg.id}-st-${sIdx}`} className={st.ok ? undefined : 'is-fail'}>
                          <span>{visibleStepLabel(st.label || st.tool)}</span>
                          <span>{st.ok ? `${(st.durationMs / 1000).toFixed(1)}s` : t('失败')}</span>
                        </li>
                      ))}
                    </ul>
                  </details>
                )}
                {msg.role === 'assistant' && !msg.error && !cardOnly && (
                  <footer className="whale-msg-meta is-actions-only">
                    {editions && <span className="chat-editions">
                      <button disabled={locked} aria-label={t('上一版')} onClick={() => choose(-1)}>‹</button>
                      {editions.findIndex(v => v.id === msg.id)+1}/{editions.length}
                      <button disabled={locked} aria-label={t('下一版')} onClick={() => choose(1)}>›</button>
                    </span>}
                    <button className="whale-copy-btn" aria-label={t('更多操作')} onClick={() => setActions(actions === msg.id ? '' : msg.id)}>•••</button>
                    <button
                      type="button"
                      className="whale-copy-btn"
                      aria-label={t('复制回复')}
                      onClick={() => copyReply(msg.id, msg.modelText || msg.text)}
                    >
                      {copiedId === msg.id ? <Check size={13} /> : <Copy size={13} />}
                    </button>
                    {!msg.steps?.some(step => agendaTarget(step) || (step.ok &&
                      (step.tool === 'whale_memory_save' || step.tool === 'whale_knowledge_save'))) && <button
                      type="button"
                      className="whale-copy-btn"
                      aria-label={t('重新生成')}
                      title={t('重新生成')}
                      disabled={sending || msg.local}
                      onClick={() => {
                        const prevUser = [...messages.slice(0, msgIdx)].reverse().find(m => m.role === 'user' && !m.steered)
                        if (prevUser) {
                          void sendText(prevUser.submitText ?? prevUser.text, prevUser.images ?? [], {
                            skipAppendUser: true,
                            replaceAssistantId: msg.id,
                          })
                        }
                      }}
                    >
                      <RotateCcw size={12} />
                    </button>}

                  </footer>
                )}
                {msg.role === 'assistant' && !msg.error && msg.suggestions && msg.suggestions.length > 0 && msg.id === messages[messages.length - 1]?.id && (
                  <div className="whale-next-suggestions" aria-label={t('建议下一步')}>
                    {msg.suggestions.map((sug, idx) => (
                      <button
                        key={`${msg.id}-sug-${idx}`}
                        type="button"
                        className="whale-next-chip"
                        disabled={sending}
                        onClick={() => {
                          const chip = msg.local ? entrustChip(sug) : null
                          if (!sending && chip) void sendText(chip.label, undefined, { entrustAction: chip.command })
                          else if (!sending) void sendText(sug)
                        }}
                      >
                        {msg.local ? entrustChip(sug)?.label ?? sug : sug}
                      </button>
                    ))}
                  </div>
                )}
                {actions === msg.id && <div className="chat-controls">
                  <button onClick={() => { setInput('> ' + msg.text.slice(0,600).replace(/\n/g,'\n> ') + '\n\n' + input); setActions(''); inputRef.current?.focus() }}>{t('引用回复')}</button>
                  <button onClick={() => { updateSessionMessages(activeId, old => old.map(m => m.id === msg.id ? {...m, favorite: !m.favorite} : m)); setActions('') }}>{msg.favorite ? t('取消收藏') : t('收藏')}</button>
                  <button onClick={() => setActions('')}>{t('关闭')}</button>
                </div>}
              </article>
            )
          })
        )}
        {end < messages.length && <button className="chat-older" type="button" onClick={reader.newer}>
          {en ? 'Newer messages' : '查看后续消息'}</button>}
        {showLiveReply && (
            <div className="whale-msg whale-msg-assistant" data-live-reply="true">
              {projectRunning && activeTask?.sessionId === currentSession.id && (
                <div className="whale-task-progress-card" role="status" aria-label={t('任务阶段进展')}>
                  <div className="whale-task-progress-head">
                    <span className="whale-task-badge is-running">
                      {activeTask.mode === 'execute' ? t('自主执行') : t('项目推演')} · {activeTask.project}
                    </span>
                    <button
                      type="button"
                      className="whale-plan-mini-btn is-danger"
                      onClick={() => { void cancelCurrentTurn() }}
                    >
                      {t('停止任务')}
                    </button>
                  </div>
                  {(() => {
                    const progressLines = liveParts
                      .filter((p): p is Extract<WhaleMsgPart, { kind: 'progress' }> => p.kind === 'progress')
                      .map(p => p.text)
                      .filter(Boolean)
                    const fallbackStage = progressLines.length === 0
                      ? [workStatus.detail || workStatus.label].filter(Boolean)
                      : []
                    const stages = progressLines.length > 0 ? progressLines : fallbackStage
                    return stages.length > 0 ? (
                      <ul className="whale-task-stage-list">
                        {stages.slice(-4).map((line, sIdx) => (
                          <li key={`live-stage-${sIdx}`}>{line}</li>
                        ))}
                      </ul>
                    ) : null
                  })()}
                </div>
              )}
              {!!streamingSteps.length && <AgendaReceipts steps={streamingSteps}
                open={openAgenda ?? (() => onNavigate('agenda'))}/>}
              <WorkingIndicator
                label={workStatus.label}
                detail={workStatus.detail}
                category={workStatus.category}
                active={!streamingText.trim() || workStatus.label === '正在等你确认' || workStatus.label === '正在停下来'}
                elapsedSec={streamingText.trim() ? waitElapsedSec : 0}
              />
              {!streamingText.trim() && waitElapsedSec >= 5 && <details className="chat-progress">
                <summary>{t('执行详情')} · {waitElapsedSec}s · {streamingSteps.length} {t('步')}</summary>
                {streamingSteps.map((step,i) => <div key={i}>{step.ok ? '✓' : '–'} {visibleStepLabel(step.label, step.tool)}</div>)}
                <button onClick={() => onNavigate('assistant-progress')}>{t('查看任务')}</button>
              </details>}
              {cancelStalled && <div role="alert" className="chat-controls">
                <span>{t('尚未确认停止，请先核对任务')}</span>
                <button onClick={() => { void cancelCurrentTurn() }}>{t('重试停止')}</button>
                <button onClick={() => {
                  activeRequestRef.current = null
                  resetStreamFrameRef.current?.()
                  setSending(false)
                  setProjectRunning(false)
                  setActiveTask(null)
                  quickTaskActiveRef.current = false
                  setStreamingPhase('')
                  updateSessionMessages(activeId, prev => prev.map(m => m.delivery === 'sending' ? {...m, delivery:'unknown',local:true} : m))
                }}>{t('退出等待，任务可能仍在运行')}</button>
              </div>}
              {(() => {
                const showTaskProgress = projectRunning && activeTask?.sessionId === currentSession.id
                const visibleLiveParts = showTaskProgress
                  ? liveParts.filter(part => part.kind !== 'progress')
                  : liveParts
                return visibleLiveParts.length > 0 ? (
                  <div className="whale-msg-bubble-stack">
                    {visibleLiveParts.map((part, index) => renderPartBody({ id: 'live', role: 'assistant', text: '' }, part, index))}
                  </div>
                ) : null
              })()}
              {debugReasoningEnabled() && debugReasoning && (
                <details className="whale-reasoning-box is-live">
                  <summary>调试</summary>
                  <div className="whale-reasoning-body">{debugReasoning}</div>
                </details>
              )}
              {streamingText && (
                <ChatMarkdown className="whale-msg-bubble whale-markdown whale-streaming" text={stripStreamingMarker(streamingText)} />
              )}
            </div>
        )}
      </div>

      <div className="whale-composer-dock">
      {isVisible && greeting && !slashOpen && <WhaleDesk focusId={focusErrand} bridge={bridge}
        sessionIds={JSON.stringify(sessions.map(s => s.id))} resume={setActiveId}
        draft={text => setInput(prev => [prev, text].filter(Boolean).join('\n'))}/>}
      {isVisible && settledMessages.length > 0 && !sending && !projectAction && (
        <WhaleDesk key={currentSession.id} focusId={focusErrand} active={currentSession.id} revision={messages.length}
          bridge={bridge} sessionIds={JSON.stringify(sessions.map(s => s.id))} resume={setActiveId}
          recover={!input.trim() && !pendingImages.length && !pendingFiles.length && !resolvingApprovalId && !projectRunning
            ? (id, token) => void sendText('从上次核实的进度继续', undefined,
              { entrustAction: 'recover ' + id + ' ' + token, skipAppendUser: true }) : undefined}
          resolved={(id, token) => void sendText('我已处理未核实的填写，继续其他步骤', undefined,
            { entrustAction: 'resolved ' + id + ' ' + token })}
          proceed={id => void sendText('继续办理这件托付', undefined, { entrustAction: 'resume ' + id })}
          recheck={(id, token) => void sendText(token ? '按新条件复查并更新材料' : '按原条件复查并更新材料', undefined,
            { entrustAction: token ? 'follow ' + id + ' ' + token : 'refresh ' + id })}
          finish={id => void sendText('已办完', undefined, { entrustAction: 'done ' + id })}
          draft={text => { setInput(prev => [prev,text].filter(Boolean).join('\n')); inputRef.current?.focus() }} />
      )}
      {projectAction && !sending && (
        <div className="whale-project-controls">
          <div role="group" aria-label={t('项目推演')}>
            {projectActions.map(([action, label]) => (
              <button type="button" key={action} aria-pressed={projectAction === action}
                onClick={() => {
                  setInput(input.trimStart().replace(/^／/, '/').replace(projectCommand, '/' + action + ' '))
                  inputRef.current?.focus()
                }}>{t(label)}</button>
            ))}
          </div>
          <small>{projectAction === 'execute' ? t('项目名 [@timer 或 @stopwatch，可用 + 串联并返回] 检查目标 · 读取设备或设置并存档，指定标签才控屏')
            : projectAction === 'mission' ? t('项目名 目标 · 自动读取项目约束，分步分析并复核，最多调用模型 7 次')
            : projectAction === 'pin' ? t('项目名 字段=值 · 写入长期记忆，同名字段会更新')
            : projectAction === 'unpin' ? t('项目名 字段 · 删除该条长期记忆')
            : projectAction === 'resume' ? t('项目名 · 从上次完成的步骤继续，可能产生模型费用')
            : projectAction === 'discard' ? t('项目名 · 永久清除未完成的进度')
            : t('项目名 · 查看已保存的项目约束')}</small>
        </div>
      )}
      {((showArchiveHint && !projectAction) || slashOpen) && (
        <div className="whale-composer-assist" data-quick={slashOpen && !showCommands} aria-label={t('快捷指令与归档建议')}>
          {showArchiveHint && (
            <button
              type="button"
              className="whale-assist-pill is-accent"
              aria-label={t('顺手存入资料库并总结')}
              title={t('顺手存入资料库并总结')}
              onClick={() => {
                void sendText(`帮我把下面内容存入本地资料库并提炼核心要点：\n\n${input.trim()}`)
              }}
            >
              {style !== 'simple' ? <CuteIcon name="memory" size={19} /> : <BookmarkCheck size={14} aria-hidden="true" />}
            </button>
          )}
          {slashOpen && !showCommands && <>
            <button type="button" className="whale-assist-pill" onClick={() => { setSlashOpen(false); fileInputRef.current?.click() }}>
              <ImagePlus size={17} aria-hidden="true"/>{en ? 'Attach' : '添加文件或照片'}</button>
            <button type="button" className="whale-assist-pill" onClick={() => prepareLocal('remind')}>
              <BellRing size={17} aria-hidden="true"/>{en ? 'Remind me' : '提醒我'}</button>
            <button type="button" className="whale-assist-pill" onClick={() => prepareLocal('note')}>
              <NotebookPen size={17} aria-hidden="true"/>{en ? 'Quick note' : '随手记'}</button>
            <button type="button" className="whale-assist-pill" onClick={() => { setSlashOpen(false); setGuideOpen(true) }}>
              <Compass size={17} aria-hidden="true"/>{en ? 'On screen' : '随行控屏'}</button>
            {taskButton}
            <button type="button" className="whale-assist-pill" onClick={() => setMoreCommands(true)}>
              <Ellipsis size={17} aria-hidden="true"/>{en ? 'More' : '更多'}</button>
          </>}
          {showCommands && <>
            <button type="button" className="whale-assist-pill" onClick={openPicker}>
              <Search size={17} aria-hidden="true"/>{en ? 'Quote conversation' : '引用对话'}</button>
            {hasDraft && <button type="button" className="whale-assist-pill" onClick={() => { setSlashOpen(false); void toggleVoiceRecord() }}>
              <Mic size={17} aria-hidden="true"/>{t('语音输入')}</button>}
            <button type="button" className="whale-assist-pill" onClick={() => { setSlashOpen(false); setWorkspaceOpen(true) }}>
              <FolderOpen size={17} aria-hidden="true"/>{t('AI 工作目录')}</button>
            <button type="button" className="whale-assist-pill" onClick={() => { setSlashOpen(false); onNavigate('assistant-memory') }}>
              <BookOpen size={17} aria-hidden="true"/>{t('记忆与资料')}</button>
            <button type="button" className="whale-assist-pill" onClick={() => { setSlashOpen(false); onNavigate('tools') }}>
              <Hammer size={17} aria-hidden="true"/>{t('功能工坊')}</button>
          </>}
          {showCommands && (
            <button type="button" className="whale-assist-pill is-accent" onClick={() => {
              setInput(previous => '/execute ' + (previous === '/' ? '' : previous))
              setSlashOpen(false)
              inputRef.current?.focus()
            }}>{t('自主执行')}</button>
          )}
          {showCommands && (
            <button type="button" className="whale-assist-pill is-accent" onClick={() => {
              setInput(previous => '/mission ' + (previous === '/' ? '' : previous))
              setSlashOpen(false)
              inputRef.current?.focus()
            }}>{t('项目推演')}</button>
          )}
          {showCommands && (
            <button type="button" className="whale-assist-pill" onClick={openPicker}>
              <Search size={14} aria-hidden="true" /> {t('引用历史消息')}
            </button>
          )}
          {showCommands && QUICK_SLASH_ACTIONS.map(act => (
            <button
              key={act.id}
              type="button"
              className="whale-assist-pill"
              disabled={sending}
              onClick={() => {
                if (act.sendNow) {
                  void sendText(act.prefix)
                } else {
                  setInput(act.prefix + input.replace(/^\//, ''))
                  setSlashOpen(false)
                  inputRef.current?.focus()
                }
              }}
            >
              {t(act.label)}
            </button>
          ))}
        </div>
      )}

      {browserTakeover && (
        <div className="whale-takeover-banner" role="alert">
          <div className="whale-takeover-text">
            <strong>{t('后台浏览器等待接管')}</strong>
            <span>{browserTakeover.reason || t('请完成网页登录或验证后交回继续')}</span>
          </div>
          <div className="whale-takeover-actions">
            {browserTakeover.url && (
              <button
                type="button"
                className="whale-worker-capsule-btn"
                onClick={() => {
                  try { window.open(browserTakeover.url, '_blank', 'noopener,noreferrer') } catch { /* ignore */ }
                }}
              >
                {t('打开网页')}
              </button>
            )}
            <button
              type="button"
              className="whale-worker-capsule-btn is-primary"
              onClick={() => {
                setBrowserTakeover(null)
                void sendText('我已完成网页接管确认，请继续刚才的任务。')
              }}
            >
              {t('交回继续')}
            </button>
          </div>
        </div>
      )}

      {(uploading || transcribing) && <WorkingIndicator active label={uploading ? '正在处理附件' : '正在转写语音'} />}

      {!transcribing && (voiceNote || uploadNotice) && (
        <div
          className={`whale-voice-status${recording ? ' is-recording' : ''}`}
          role="status"
          aria-label={voiceNote === '__recording__' ? t('正在听你说话') : voiceNote === '__transcribing__' ? t('正在识别语音') : (voiceNote || uploadNotice)}
        >
          {voiceNote === '__recording__' ? (
            <><span className="whale-voice-wave" aria-hidden="true"><i /><i /><i /><i /></span>{voicePartial && <span>{voicePartial}</span>}</>
          ) : voiceNote === '__transcribing__' ? (
            <span className="whale-typing-dots" aria-hidden="true"><i /><i /><i /></span>
          ) : (
            <>
              <span>{voiceNote || uploadNotice}</span>
              <button
                type="button"
                className="whale-voice-dismiss-btn"
                aria-label={t('关闭')}
                onClick={() => { setVoiceNote(''); setUploadNotice('') }}
              >
                <X size={12} />
              </button>
            </>
          )}
        </div>
      )}

      {reader.away && (
        <button
          type="button"
          className="whale-scroll-bottom-btn"
          aria-label={t('回到底部')}
          onClick={reader.latest}
        >
          <ArrowDown size={15} />
          <span>{t('回到底部')}</span>
        </button>
      )}

      {pendingFiles.length > 0 && (
        <div className="whale-file-chip-row" aria-label={t('待发送文档')}>
          {pendingFiles.map((f, idx) => (
            <span key={`pending-doc-${idx}`} className="whale-file-chip">
              <FileText size={13} aria-hidden="true" />
              <span className="whale-file-chip-name">{f.fileName}</span>
              <button
                type="button"
                aria-label={t('移除文档')}
                onClick={() => updateDraft(old => ({ ...old, files: old.files.filter((_, i) => i !== idx) }))}
              >
                <X size={11} />
              </button>
            </span>
          ))}
        </div>
      )}

      {pendingImages.length > 0 && (
        <div className="whale-image-preview-row" aria-label={t('待发送图片')}>
          {pendingImages.map((src, idx) => (
            <div key={`pending-img-${idx}`} className="whale-image-preview-item">
              <img src={src} alt="" />
              <button
                type="button"
                className="whale-image-remove-btn"
                aria-label={t('移除图片')}
                onClick={() => updateDraft(old => ({ ...old, images: old.images.filter((_, i) => i !== idx) }))}
              >
                <X size={11} />
              </button>
            </div>
          ))}
        </div>
      )}

      {isVisible && (local.draft?.panel === 'remind' || (local.receipt?.notificationStatus && !local.draft && !local.shortcut)) &&
        <ReminderAccess bridge={bridge} initial={local.draft ? undefined : local.receipt?.notificationStatus}
          notify={notifications ?? (() => onNavigate('reminders'))}/>}
      {local.receipt && !local.draft && !local.shortcut && <div className="local-commit" role={local.receipt.ok ? 'status' : 'alert'}>
        {local.receipt.ok && <Check size={16} aria-hidden="true"/>}
        <span>{local.receipt.text}</span>
        {local.receipt.undo && <button type="button" disabled={local.busy} onClick={() => void local.undo()}>{en ? 'Undo' : '撤销'}</button>}
        <button type="button" aria-label={en ? 'Dismiss' : '收起提示'} onClick={local.close}><X size={16}/></button>
      </div>}
      {local.shortcut && <div className="local-commit local-preview">
        <button type="button" className="local-edit" onClick={submitComposer}>
          <ArrowUpRight size={17} aria-hidden="true"/><span><strong>{local.shortcut.title}</strong></span>
        </button>
        <button type="button" onClick={local.dismiss}>{en ? 'Chat instead' : '改为对话'}</button>
      </div>}
      {local.draft && <>
        {local.receipt && !local.receipt.ok && <div className="local-commit" role="alert">{local.receipt.text}
          <button type="button" aria-label={en ? 'Dismiss' : '收起提示'} onClick={local.close}><X size={16}/></button>
        </div>}
        <div className="local-commit local-preview">
          <button type="button" disabled={local.busy} className="local-edit" onClick={() => {
            if (!local.draft) return
            inputRef.current?.blur()
            setReview({ draft: local.draft, source: input.trim(), session: currentSession.id })
          }}>
            {local.draft.panel === 'remind' ? <BellRing size={17}/> : local.draft.panel === 'todo' ? <ListChecks size={17}/> : <NotebookPen size={17}/>}
            <span><strong>{local.label}</strong><small dir="auto">{local.draft.title}</small></span>
            <Pencil size={14} aria-hidden="true"/>
          </button>
          <button type="button" disabled={local.busy} onClick={local.dismiss}>{en ? 'Chat instead' : '改为对话'}</button>
        </div>
      </>}
      <div className="whale-chat-composer-wrap"><form
        className="whale-chat-composer"
        onSubmit={event => {
          event.preventDefault()
          submitComposer()
        }}
      >
        <input
          ref={fileInputRef}
          disabled={uploading || recording || transcribing}
          type="file"
          accept="image/*,video/*,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.txt,.md,.csv,.json,.py,.js,.ts,.tsx,.kt,.java,.c,.cpp,.h,.v,.sv,.html,.xml,.yaml,.yml,.log,.zip"
          multiple
          hidden
          onChange={event => {
            setUploading(true)
            void handleImagePick(event.target.files).finally(() => setUploading(false))
            event.target.value = ''
          }}
        />
        <button
          type="button"
          className={`whale-slash-btn${slashOpen ? ' is-active' : ''}`}
          aria-label={t('快捷指令')}
          title={t('快捷指令')}
          aria-expanded={slashOpen}
          disabled={sending || local.busy}
          onClick={() => { setMoreCommands(false); setSlashOpen(open => !open) }}
        >
          <Plus size={21} />
        </button>
        <textarea
          ref={inputRef}
          readOnly={projectRunning || local.busy}
          rows={1}
          value={input}
          placeholder={projectRunning ? t('任务进行中，可随时停止') : sending ? t('补充或修正当前方向…') : (en ? 'Ask Whale…' : '告诉我你的想法…')}
          aria-label={t('输入消息')}
          onChange={event => {
            const val = event.target.value
            setInput(val)
            if (val === '/') setSlashOpen(true)
            else if (val === '' || projectCommand.test(val.trimStart().replace(/^／/, '/'))) setSlashOpen(false)
          }}
          onKeyDown={event => {
            if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
              event.preventDefault()
              if (input.trim() !== '' || pendingImages.length > 0 || pendingFiles.length > 0) {
                submitComposer()
              }
            }
          }}
        />
        {voiceOnly && <button
          type="button"
          className={`whale-mic-btn${recording ? ' is-recording' : ''}`}
          disabled={startingVoice || transcribing || uploading}
          aria-label={recording ? (reviewVoice ? t('停止并转写') : currentDraft.current || !connected ? (en ? 'Stop and add to draft' : '结束录音并加入草稿') : t('停止录音并发送')) : t('语音输入')}
          title={recording ? (reviewVoice ? t('停止并转写') : currentDraft.current || !connected ? (en ? 'Stop and add to draft' : '结束录音并加入草稿') : t('停止录音并发送')) : t('语音输入')}
          onClick={() => { void toggleVoiceRecord() }}
        >
          {recording ? <Square size={14} /> : <Mic size={20} />}
        </button>}
        {sending && (
          <button
            type="button"
            className="whale-send-btn is-stop"
            aria-label={t('停止生成')}
            title={t('停止生成')}
            onClick={() => { void cancelCurrentTurn() }}
          >
            <Square size={14} />
          </button>
        )}
        {!voiceOnly && (!sending || (hasDraft && !projectRunning)) && (
          <button
            type="submit"
            className={`whale-send-btn${sending ? ' is-steer' : ''}${local.draft || local.shortcut ? ' is-save' : ''}`}
            disabled={checking || local.busy || startingVoice || recording || transcribing || uploading || (input.trim() === '' && pendingImages.length === 0 && pendingFiles.length === 0)}
            aria-label={checking ? (en ? 'Checking model' : '正在读取模型配置') : local.shortcut ? openLabel : local.draft ? saveLabel : t('发送')}
            title={checking ? undefined : local.shortcut ? openLabel : local.draft ? saveLabel : t('发送')}
          >
            {checking ? <Loader2 className="spin" size={18}/> : local.shortcut ? openLabel : local.draft ? (local.busy ? '…' : en ? 'Save' : '保存') : <ArrowUp size={18} />}
          </button>
        )}
      </form></div>
      </div>
      {openPage && (
        <div
          className="whale-page-modal"
          role="dialog"
          aria-label={openPage.title}
          onClick={event => {
            if (event.target === event.currentTarget) setOpenPage(null)
          }}
        >
          <div className="whale-page-modal-card" onClick={handleCodeCopyClick}>
            <header>
              <strong>{openPage.title}</strong>
              <div className="whale-page-modal-actions">
                <button
                  type="button"
                  aria-label={t('复制回复')}
                  onClick={() => copyReply('report-modal', openPage.body)}
                >
                  {copiedId === 'report-modal' ? <Check size={14} /> : <Copy size={14} />}
                </button>
                <button type="button" aria-label={t('关闭')} onClick={() => setOpenPage(null)}><X size={14} /></button>
              </div>
            </header>
            <ChatMarkdown className="whale-page-modal-body whale-markdown" text={openPage.body} />
          </div>
        </div>
      )}
      {workspaceOpen && <AiWorkspaceModal bridge={bridge} onClose={() => setWorkspaceOpen(false)} />}
      {isVisible && taskSheetOpen && taskPrefill && <WhaleTaskSheet
        initial={taskPrefill} bridge={bridge} connected={connected}
        connect={connect && (form => {
          connectingTask.current = { form, source: taskSource.current, session: currentSession.id }
          setTaskSheetOpen(false)
          connect()
        })}
        hasAttachments={pendingImages.length > 0 || pendingFiles.length > 0}
        sending={sending || projectRunning || checkingModel}
        onBusy={setStartingTask}
        onClose={() => setTaskSheetOpen(false)}
        onSubmit={(command, taskDisplay) => {
          setTaskSheetOpen(false)
          const original = taskSource.current
          if (original) setInput(previous => previous.trim() === original ? '' : previous)
          void sendText(command, [], { taskDisplay })
        }}
        onStarted={(id, title) => {
          const original = taskSource.current
          if (original) setInput(previous => previous.trim() === original ? '' : previous)
          setTaskSheetOpen(false)
          workers.changed()
          if (visibleNow.current) workers.open(workerFrom({ id, title, pending: true, state: 'queued' }))
        }}
      />}
    </section>
  )
}
