import { describe, expect, it } from 'vitest'
import {
  applyApprovalStates,
  applyChatEvent,
  approvalCardCopy,
  approvalOnly,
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
  REPORT_PAGE_CHARS,
  shouldHandoffSlowTool,
  shouldResumeWithoutUserMessage,
  slowToolHandoffMs,
} from './whaleMessageParts'

describe('message parts migration', () => {
  it('turns a legacy single-content message into a final part and keeps the text', () => {
    const message = migrateStoredMessage({
      id: 'a-1',
      role: 'assistant',
      text: '你好，我在。',
    })
    expect(message?.text).toBe('你好，我在。')
    expect(message?.parts).toEqual([{ kind: 'final', text: '你好，我在。' }])
    expect(message?.turnId).toBe('a-1')
  })

  it('drops stored reasoning so old thinking text is not shown again', () => {
    const message = migrateStoredMessage({
      id: 'a-3',
      role: 'assistant',
      text: '结论在这里。',
      reasoning: '这段思考不该再出现',
      reasoningMs: 3200,
      parts: [{ kind: 'final', text: '结论在这里。' }],
    })
    expect(message?.text).toBe('结论在这里。')
    expect(message?.reasoning).toBeUndefined()
    expect(message?.reasoningMs).toBeUndefined()
    expect(JSON.stringify(message)).not.toContain('这段思考不该再出现')
  })

  it('keeps already stored parts', () => {
    const message = migrateStoredMessage({
      id: 'a-2',
      role: 'assistant',
      text: '终稿',
      parts: [{ kind: 'ack', text: '我先查一下' }, { kind: 'final', text: '终稿' }],
    })
    expect(message?.parts?.map(part => part.kind)).toEqual(['ack', 'final'])
  })
})

describe('native history replay', () => {
  it('uses model text, drops local and steered turns, and does not keep only the last 14', () => {
    const prior: Array<{
      id: string
      role: 'user' | 'assistant'
      text: string
      modelText?: string
      turnId: string
      local?: boolean
      steered?: boolean
    }> = Array.from({ length: 20 }, (_, index) => ({
      id: `m-${index}`,
      role: index % 2 === 0 ? 'user' : 'assistant',
      text: index % 2 === 0 ? `界面文字${index}` : `拼接了开场白的界面文字${index}`,
      modelText: index % 2 === 0 ? undefined : `模型原文${index}`,
      turnId: `turn-${index}`,
    }))
    prior.push({ id: 'local-user', role: 'user', text: '好的', turnId: 'local', local: true })
    prior.push({ id: 'steer', role: 'user', text: '插一句', turnId: 'steer', steered: true })
    const rebuilt = buildNativeHistoryRequest(prior, null)
    expect(rebuilt.sendHistory).toBe(true)
    expect(rebuilt.history).toHaveLength(20)
    expect(rebuilt.history?.some(item => item.text.includes('开场白'))).toBe(false)
    expect(rebuilt.history?.some(item => item.text === '模型原文1')).toBe(true)
    expect(rebuilt.history?.some(item => item.text === '好的' || item.text === '插一句')).toBe(false)
    expect(rebuilt.clientTurnIndex).toBe(11)
    const next = buildNativeHistoryRequest(prior, rebuilt.clientTurnIndex - 1)
    expect(next.sendHistory).toBe(false)
    expect(next.history).toBeUndefined()
    const windowed = prior.slice(-4)
    const stalled = buildNativeHistoryRequest(windowed, 20)
    expect(stalled.clientTurnIndex).toBe(21)
    expect(stalled.sendHistory).toBe(false)
    expect(stalled.history).toBeUndefined()
  })

  it('falls back to text when an old stored message has no model text', () => {
    const migrated = migrateStoredMessage({ id: 'old-1', role: 'assistant', text: '旧回复' })
    expect(migrated?.modelText).toBeUndefined()
    const request = buildNativeHistoryRequest(migrated ? [migrated] : [], null)
    expect(request.history).toEqual([{ role: 'assistant', text: '旧回复' }])
  })
})

describe('approval cards', () => {
  it('moves a pending card through completed, cancelled, expired and a stale approve', () => {
    let parts = applyChatEvent([], {
      type: 'approval',
      approvalId: 'ap-1',
      tool: 'whale_share_text',
      summary: '发给小王',
    })
    expect(approvalCardCopy('pending').actionable).toBe(true)
    expect(parts[0]).toMatchObject({ kind: 'card', card: { state: 'pending', approvalId: 'ap-1' } })

    parts = applyChatEvent(parts, { type: 'approval', approvalId: 'ap-1', tool: 'whale_share_text', state: 'cancelled' })
    expect(parts[0]).toMatchObject({ card: { state: 'cancelled' } })
    expect(approvalCardCopy('cancelled')).toEqual({
      actionable: false,
      detail: '任务已停止，这次确认不再执行。',
    })

    const expired = applyApprovalStates(parts, [{ id: 'ap-1', state: 'expired' }])
    expect(expired[0]).toMatchObject({ card: { state: 'expired' } })
    expect(approvalCardCopy('expired').actionable).toBe(false)

    expect(approvalStateFromResult(true, { ok: false, status: 'completed', executed: false })).toBe('completed')
    expect(approvalCardCopy('completed').detail).toBe('任务已经结束，这次点击没有再执行。')
    expect(approvalStateFromResult(true, { ok: false, status: 'stale', executed: false })).toBe('stale')
    expect(approvalStateFromResult(true, { ok: true, status: 'accepted', executed: true })).toBe('accepted')
    expect(approvalStateFromResult(false, { ok: true, status: 'declined', executed: false })).toBe('declined')
    expect(approvalStateFromResult(true, { ok: false, status: 'already', executed: false, already: true })).toBe('already')
    expect(approvalCardCopy('already').detail).toBe('已经确认过了，没有再次执行。')
    expect(approvalStateFromResult(true, undefined)).toBe('pending')
    expect(approvalStateFromResult(true, { ok: false, status: 'accepted' })).toBe('failed')
    expect(approvalCardCopy('failed').actionable).toBe(false)
  })

  it('keeps one concrete receipt when a tool result beats a pending turn update', () => {
    const approval = { type: 'approval' as const, approvalId: 'ap-1', tool: 'whale_share_text', summary: '打开系统分享面板' }
    const pending = applyChatEvent([], approval)
    expect(approvalOnly(pending)).toBe(true)
    expect(approvalOnly([])).toBe(false)
    expect(approvalOnly(finalizeTurn(pending, '有两种做法'))).toBe(false)
    expect(finalizeTurn(pending, '等待你确认。')).toEqual(pending)
    expect(finalizeTurn(pending, 'Waiting for your confirmation.')).toEqual(pending)
    const receipt = recordApproval(pending, 'ap-1', 'accepted', '已打开面板')
    expect(receipt[0]).toMatchObject({ card: { state: 'accepted', resultNote: '已打开面板' } })
    expect(recordApproval(receipt, 'ap-1', 'already', '')).toEqual(receipt)
    expect(applyApprovalStates(receipt, [{ id: 'ap-1', state: 'pending' }])).toEqual(receipt)
    expect(applyChatEvent(receipt, { ...approval, state: 'completed' })).toEqual(receipt)
    expect(recordApproval(receipt, 'ap-2', 'declined', '')).toBe(receipt)
    expect(finalizeTurn(pending, '等待你确认。', [
      { tool: 'whale_file_export', label: '已生成：午餐.txt', ok: true, durationMs: 2 },
    ])[1]).toMatchObject({ kind: 'attachment', fileName: '午餐.txt' })
  })
})

describe('ack retention', () => {
  it('keeps the acknowledgement and interim text after the final reply arrives', () => {
    let parts = applyChatEvent([], { type: 'ack', text: '我先看下设备状态' })
    parts = applyChatEvent(parts, { type: 'interim', text: '电量读到了。' })
    parts = applyChatEvent(parts, { type: 'progress', text: '读取手机综合状态', level: 'result' })
    const finalParts = finalizeTurn(parts, '结论：电量还有 80%。', [])
    expect(finalParts[0]).toEqual({ kind: 'ack', text: '我先看下设备状态' })
    expect(finalParts.some(part => part.kind === 'text' && part.text === '电量读到了。')).toBe(true)
    expect(finalParts.some(part => part.kind === 'final' && part.text.includes('80%'))).toBe(true)
    expect(messagePlainText(finalParts)).toContain('我先看下设备状态')
    expect(messagePlainText(finalParts)).toContain('80%')
  })

  it('does not duplicate a second ack in the same turn', () => {
    const once = applyChatEvent([], { type: 'ack', text: '我先去查证一下' })
    const twice = applyChatEvent(once, { type: 'ack', text: '另一句' })
    expect(twice.filter(part => part.kind === 'ack')).toHaveLength(1)
  })

  it('peels interim text out of the streaming buffer so it is not shown twice', () => {
    expect(peelStreamedInterim('我先看一下。\n结论还在写', '我先看一下。')).toBe('结论还在写')
  })
})

describe('progress events', () => {
  it('records result, blocker and plan without repeating the same line', () => {
    let parts = applyChatEvent([], { type: 'progress', text: '查到三篇', level: 'result' })
    parts = applyChatEvent(parts, { type: 'progress', text: '查到三篇', level: 'result' })
    parts = applyChatEvent(parts, { type: 'progress', text: '网页打不开', level: 'blocker' })
    parts = applyChatEvent(parts, { type: 'progress', text: '改成先搜本地', level: 'plan' })
    const progress = parts.filter(part => part.kind === 'progress')
    expect(progress).toHaveLength(3)
    expect(progress.map(part => part.kind === 'progress' ? part.level : '')).toEqual(['result', 'blocker', 'plan'])
  })

  it('stores a human phrase when a progress line names a tool', () => {
    const parts = applyChatEvent([], { type: 'progress', text: '正在执行工具：whale_web_fetch', level: 'result' })
    const progress = parts.find(part => part.kind === 'progress')
    expect(progress && progress.kind === 'progress' ? progress.text : '').toBe('正在读网页')
  })
})

describe('chips on demand', () => {
  it('uses explicit chips and does not invent a tail for a plain answer', () => {
    expect(chipsOnDemand(['继续查', '先停'], '已经查完了。')).toEqual(['继续查', '先停'])
    expect(chipsOnDemand(undefined, '已经帮你把桌宠尺寸调到 160dp 了。')).toEqual([])
    expect(chipsOnDemand([], '接下来随便看看就好。')).toEqual([])
  })

  it('offers chips only for an explicit choice', () => {
    expect(chipsOnDemand([], '你还没说今晚吃还是改明天？')).toEqual(['今晚吃', '改明天', '先不急'])
    expect(chipsOnDemand([], '周末客流数据是否去重？\n接下来带好样机。')).toEqual([])
    expect(chipsOnDemand([], '你希望我具体设置哪一项提醒吗？')).toEqual([])
    expect(chipsOnDemand([], '要不要试试？')).toEqual([])
    expect(chipsOnDemand([], '计划还是照旧。')).toEqual([])
  })
})

describe('friendly errors and local confirmation', () => {
  it('hides raw exception text and keeps a retry affordance', () => {
    const error = friendlyError('java.lang.IllegalStateException: boom at Engine.kt:12')
    expect(error.text).not.toContain('Exception')
    expect(error.retry).toBe(true)
    expect(friendlyError('请先在「我的 → 模型与密钥」中配置 API Key').openModels).toBe(true)
    expect(friendlyError('timeout of 5000ms').text).toContain('网络')
  })

  it('answers a short thanks locally', () => {
    expect(localConfirmation('谢谢')).toEqual({ emoji: '💛', reply: '收到' })
    expect(localConfirmation('帮我查电量')).toBeNull()
  })
})

describe('background handoff thresholds', () => {
  it('hands off slow foreground tools at 25 seconds, not 5', () => {
    expect(slowToolHandoffMs()).toBe(25_000)
    expect(shouldHandoffSlowTool('whale_web_fetch', false)).toBe(true)
    expect(shouldHandoffSlowTool('whale_code_run', false)).toBe(true)
    expect(shouldHandoffSlowTool('whale_web_fetch', true)).toBe(false)
    expect(shouldHandoffSlowTool('whale_device_status', false)).toBe(false)
  })

  it('resumes a persisted task without waiting for the next user message, inside the age window', () => {
    expect(shouldResumeWithoutUserMessage(1_000, false)).toBe(true)
    expect(shouldResumeWithoutUserMessage(1_000, true)).toBe(false)
    expect(shouldResumeWithoutUserMessage(9_000_000, false)).toBe(false)
  })
})

describe('long replies become a page', () => {
  it('keeps a short summary in the chat and a page card', () => {
    const body = '结论先说。\n\n' + '细节'.repeat(REPORT_PAGE_CHARS)
    const parts = finalizeTurn([], body, [])
    const page = parts.find(part => part.kind === 'page')
    expect(page && page.kind === 'page' ? page.summary.length : 0).toBeLessThan(body.length)
    expect(messagePlainText(parts).length).toBeLessThan(body.length)
  })
})
