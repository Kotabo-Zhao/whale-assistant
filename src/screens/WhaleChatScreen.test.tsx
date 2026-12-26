import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { WhaleChatScreen } from './WhaleChatScreen'

const mockChat = vi.fn<RuntimeBridge['whaleNativeChat']>()

const mockBridge = {
  whaleNativeChat: (req: Parameters<RuntimeBridge['whaleNativeChat']>[0]) => mockChat(req),
  companionDashboard: undefined,
  addWhaleChatListener: undefined,
  addKnowledgeCapturesListener: undefined,
  addAssistantBriefingsListener: undefined,
  startVoiceRecording: vi.fn().mockResolvedValue({ ok: true }),
  stopVoiceRecording: vi.fn().mockResolvedValue({ ok: true, text: '明早七点半设个闹钟' }),
  testVoiceSpeak: vi.fn().mockResolvedValue({ ok: true }),
  stopVoiceSpeaking: vi.fn().mockResolvedValue({ ok: true }),
} as unknown as RuntimeBridge

function seedApproval() {
  const session = {
    id: 's-approval',
    title: '确认',
    updatedAt: Date.now(),
    modelTurn: 2,
    messages: [
      {
        id: 'a-1',
        role: 'assistant',
        text: '需要确认',
        parts: [{
          kind: 'card',
          card: {
            type: 'approval',
            approvalId: 'ap-1',
            tool: 'whale_share_text',
            summary: '发给小王',
            state: 'pending',
          },
        }],
      },
    ],
  }
  window.localStorage.setItem('whale.nativeChatSessions.v2', JSON.stringify([session]))
  window.localStorage.setItem('whale.nativeChatActiveSession.v2', 's-approval')
}

describe('WhaleChatScreen', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    window.localStorage.clear()
    mockChat.mockResolvedValue({
      reply: '已收到，正在为你处理。',
      steps: [{ tool: 'whale_device_status', label: '读取手机综合状态', ok: true, durationMs: 42 }],
      model: 'deepseek-chat',
      elapsedMs: 320,
      mode: 'native_direct_sse',
    })
  })

  it('routes a linked to-do notification to the correct record and skips notification-only chats on home', async () => {
    const openAgenda = vi.fn()
    const id = 'b06c8735-35e0-47e0-a46d-eaf445712d95'
    const detail = { outboxKey: 'todo-reminder:' + id + ':1782503112000', source: 'reminder', reply: '给猫换水' }
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} openAgenda={openAgenda}/>)
    act(() => { window.dispatchEvent(new CustomEvent('whale:assistant-push', { detail })) })
    fireEvent.click(await screen.findByRole('button', { name: /待办提醒.*给猫换水/ }))
    expect(openAgenda).toHaveBeenCalledWith({ kind: 'tasks', id })
    fireEvent.click(screen.getByRole('button', { name: '新对话' }))
    expect(screen.queryByRole('button', { name: /继续聊.*新对话/ })).toBeNull()
  })

  it('shows a local reminder as a single literal card and opens the original agenda item', () => {
    const openAgenda = vi.fn()
    const id = 'b06c8735-35e0-47e0-a46d-eaf445712d95'
    const outboxKey = 'recurring:' + id + ':1782503112000'
    const detail = { outboxKey, source: 'reminder', title: '重复提醒', reply: '练习 **十分钟** [查看](https://example.org)' }
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} openAgenda={openAgenda}/>)
    const input = screen.getByRole('textbox')
    fireEvent.change(input, { target: { value: '没写完的草稿' } })
    act(() => {
      window.dispatchEvent(new CustomEvent('whale:assistant-push', { detail }))
      window.dispatchEvent(new CustomEvent('whale:assistant-push', { detail }))
    })
    const card = screen.getByRole('button', { name: /重复提醒.*练习/ })
    expect(card).toHaveTextContent(detail.reply)
    expect(screen.queryByRole('link')).toBeNull()
    expect(screen.queryByRole('button', { name: '重新生成' })).toBeNull()
    fireEvent.click(card)
    expect(openAgenda).toHaveBeenCalledWith({ kind: 'routines', id })
    expect(input).toHaveValue('没写完的草稿')
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('opens study setup locally and only starts the guide after a tap', async () => {
    const companionDashboard = vi.fn().mockResolvedValue({ ok: true, status: 'ready', active: false })
    render(<WhaleChatScreen bridge={{ ...mockBridge, companionDashboard }} onNavigate={vi.fn()} />)
    const input = screen.getByRole('textbox')
    fireEvent.change(input, { target: { value: '帮我用百词斩自动学习' } })
    fireEvent.click(screen.getByRole('button', { name: '打开' }))
    const button = await screen.findByRole('button', { name: '打开百词斩' })
    expect(mockChat).not.toHaveBeenCalled()
    expect(companionDashboard).not.toHaveBeenCalledWith(expect.objectContaining({ operation: 'guideStart' }))
    fireEvent.click(button)
    await waitFor(() => expect(companionDashboard).toHaveBeenCalledWith({
      operation: 'guideStart', study: true, mode: 'drive', voice: false,
    }))
    await waitFor(() => expect(input).toHaveValue(''))
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('previews a spoken lookup, then launches one approved app locally on submit', async () => {
    const companionDashboard = vi.fn<RuntimeBridge['companionDashboard']>().mockResolvedValue({ ok: true, status: 'ready', active: false,
      apps: [{ packageName: 'example.reader', label: '阅读器' }] })
    const stopVoiceRecording = vi.fn().mockResolvedValue({ ok: true, text: '在阅读器里找目录' })
    render(<WhaleChatScreen bridge={{ ...mockBridge, companionDashboard, stopVoiceRecording }} onNavigate={vi.fn()}/>)
    fireEvent.click(screen.getByRole('button', { name: '语音输入' }))
    fireEvent.click(await screen.findByRole('button', { name: '停止录音并发送' }))
    expect(await screen.findByText('打开阅读器找「目录」')).toBeVisible()
    const input = screen.getByRole('textbox')
    expect(input).toHaveValue('在阅读器里找目录')
    expect(companionDashboard).not.toHaveBeenCalledWith(expect.objectContaining({ operation: 'guideStart' }))
    fireEvent.click(screen.getByRole('button', { name: '打开' }))
    await waitFor(() => expect(input).toHaveValue(''))
    const launches = companionDashboard.mock.calls.filter(args => args[0].operation === 'guideStart')
    expect(launches).toEqual([[{ operation: 'guideStart', mode: 'drive', study: false, voice: false,
      launchPackage: 'example.reader', findLabel: '目录' }]])
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('leaves a lookup draft intact if the user closes setup', async () => {
    const companionDashboard = vi.fn().mockResolvedValue({ ok: true, status: 'permission', active: false })
    render(<WhaleChatScreen bridge={{ ...mockBridge, companionDashboard }} onNavigate={vi.fn()}/>)
    const input = screen.getByRole('textbox')
    fireEvent.change(input, { target: { value: '打开地图找搜索' } })
    fireEvent.click(screen.getByRole('button', { name: '打开' }))
    expect(await screen.findByText('去系统设置')).toBeVisible()
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '关闭' }))
    expect(input).toHaveValue('打开地图找搜索')
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('shows the intended agenda before a local request and lets the user choose chat instead', async () => {
    const onNavigate = vi.fn()
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={onNavigate}/>)
    const input = screen.getByRole('textbox')
    fireEvent.change(input, { target: { value: '明天有什么安排？' } })
    expect(screen.getByText('明天的安排')).toBeInTheDocument()
    expect(onNavigate).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '查看' }))
    expect(onNavigate).toHaveBeenCalledWith('agenda-tomorrow')
    expect(input).toHaveValue('')
    expect(mockChat).not.toHaveBeenCalled()
    fireEvent.change(input, { target: { value: '打开控屏' } })
    fireEvent.click(screen.getByRole('button', { name: '改为对话' }))
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => expect(mockChat).toHaveBeenCalledOnce())
  })

  it('keeps real agenda receipts when the connection drops during the summary and never queues a duplicate', async () => {
    const openAgenda = vi.fn()
    const id = '35151eeb-4f16-4a5f-a29f-c612b2a5600c'
    let reject!: (reason: Error) => void
    let emit!: Parameters<NonNullable<RuntimeBridge['addWhaleChatListener']>>[0]
    mockChat.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
    const bridge: RuntimeBridge = { ...mockBridge, addWhaleChatListener: listener => {
      emit = listener
      return Promise.resolve({ remove: () => Promise.resolve() })
    } }
    render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()} openAgenda={openAgenda}/>)
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '过一阵子叫我记得收衣服，二十分钟吧' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => expect(mockChat).toHaveBeenCalledOnce())
    const request = mockChat.mock.calls[0][0]
    const event = {
      requestId: request.requestId!, sessionId: request.sessionId!, type: 'step' as const,
      step: { tool: 'whale_reminder_set', label: '已设提醒', detail: 'reminders:' + id, durationMs: 24, ok: true,
        agenda: { title: '收衣服', localTime: '2027-01-02T19:30' } },
    }
    act(() => { emit({ ...event, requestId: 'stale' }) })
    expect(screen.queryByRole('button', { name: /查看提醒/ })).toBeNull()
    act(() => { emit(event) })
    expect(await screen.findByRole('button', { name: '查看提醒 · 收衣服' })).toBeVisible()
    expect(screen.queryByText('发送中')).toBeNull()
    act(() => { reject(new Error('Network disconnected')) })
    expect(await screen.findByText('回复中断了，下面的事项已保存。')).toBeVisible()
    expect(screen.queryByRole('button', { name: '重试' })).toBeNull()
    expect(screen.queryByRole('button', { name: '重新生成' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '查看提醒 · 收衣服' }))
    expect(openAgenda).toHaveBeenCalledWith({ kind: 'reminders', id })
    expect(mockChat).toHaveBeenCalledOnce()
  })

  it('stopping a reply cannot cancel a reminder the phone already saved', async () => {
    const id = '35151eeb-4f16-4a5f-a29f-c612b2a5600c'
    const openAgenda = vi.fn()
    mockChat.mockResolvedValueOnce({
      reply: '已停止。', cancelled: true, mode: 'native_direct_sse', model: 'fixture', elapsedMs: 24,
      steps: [{ tool: 'whale_reminder_set', label: '已设提醒', detail: 'reminders:' + id, durationMs: 24, ok: true,
        agenda: { title: '收衣服', localTime: '2027-01-02T19:30' } }],
    })
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} openAgenda={openAgenda}/>)
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '等一会儿麻烦叫我收衣服，二十分钟以后' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    expect(await screen.findByText('已停止回复，下面的事项已保存。')).toBeVisible()
    expect(screen.queryByText('已取消')).toBeNull()
    expect(screen.queryByRole('button', { name: '重新生成' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '查看提醒 · 收衣服' }))
    expect(openAgenda).toHaveBeenCalledWith({ kind: 'reminders', id })
    expect(mockChat).toHaveBeenCalledOnce()
  })

  it('submits the whole multi-part request once without a local side effect', async () => {
    const companionDashboard = vi.fn().mockResolvedValue({ ok: true, items: [] })
    render(<WhaleChatScreen bridge={{ ...mockBridge, companionDashboard }} onNavigate={vi.fn()}/>)
    const message = '明天三点提醒我开会，顺便帮我查路线'
    fireEvent.change(screen.getByRole('textbox'), { target: { value: message } })
    expect(screen.queryByRole('button', { name: '保存提醒' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await screen.findByText('已收到，正在为你处理。')
    expect(mockChat).toHaveBeenCalledOnce()
    expect(mockChat).toHaveBeenCalledWith(expect.objectContaining({ message }))
    expect(companionDashboard).not.toHaveBeenCalledWith(expect.objectContaining({ operation: 'reminderAdd' }))
  })

  it('passes a short follow-up to the same model session and opens the verified reminder from its receipt', async () => {
    const openAgenda = vi.fn()
    const id = 'dfd870fe-44b3-41b2-874e-ac282a2b144d'
    mockChat.mockResolvedValueOnce({
      reply: '按每天八点提醒吗？', steps: [], mode: 'native_direct_sse', elapsedMs: 12, model: 'fixture',
    }).mockResolvedValueOnce({
      reply: '每天八点提醒你吃早餐。', mode: 'native_direct_sse', elapsedMs: 23, model: 'fixture',
      steps: [
        { tool: 'whale_reminder_set', ok: false, durationMs: 3, label: '已过期', detail: 'reminders:' + id },
        { tool: 'whale_reminder_set', ok: true, durationMs: 9, label: '已设提醒 · 2026-12-27 08:00', detail: 'routines:' + id },
      ],
    })
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} openAgenda={openAgenda}/>)
    for (const [message, reply] of [['早餐别再忘了，帮我想个办法', '按每天八点提醒吗？'], ['好的', '每天八点提醒你吃早餐。']]) {
      fireEvent.change(screen.getByRole('textbox'), { target: { value: message } })
      fireEvent.click(screen.getByRole('button', { name: '发送' }))
      await screen.findByText(reply)
    }
    expect(mockChat).toHaveBeenCalledTimes(2)
    expect(mockChat.mock.calls[1][0]).toMatchObject({ message: '好的', sessionId: mockChat.mock.calls[0][0].sessionId })
    fireEvent.click(screen.getByRole('button', { name: '查看提醒' }))
    expect(openAgenda).toHaveBeenCalledWith({ kind: 'routines', id })
  })

  it('renders welcome state and sends a native chat turn with tool receipt', async () => {
    render(
      <WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />,
    )

    const input = screen.getByRole('textbox')
    fireEvent.change(input, { target: { value: '帮我查一下手机状态' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))

    await waitFor(() => {
      expect(mockChat).toHaveBeenCalledTimes(1)
    })
    expect(mockChat.mock.calls[0]?.[0]?.thinkingEffort).toBeUndefined()
    expect(await screen.findByText('已收到，正在为你处理。')).toBeTruthy()
  })

  it('sends the saved thinking intensity with the chat turn', async () => {
    window.localStorage.setItem('whale.thinkingEffort.v1', 'max')
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '仔细想想' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => {
      expect(mockChat).toHaveBeenCalledWith(expect.objectContaining({
        message: '仔细想想',
        thinkingEffort: 'max',
      }))
    })
  })

  it('opens local quick actions directly inside chat, without sending a message', async () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '下楼取快递' } })
    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '随手记' }))
    expect(await screen.findByRole('dialog', { name: '随手记' })).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: '关闭' }))
    expect(screen.getByRole('textbox')).toHaveValue('下楼取快递')
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('shows muted reminders, saves without a second dialog and only asks for notifications on demand', async () => {
    let status = 'PERMISSION_DENIED'
    const notifications = vi.fn()
    const companionDashboard = vi.fn<RuntimeBridge['companionDashboard']>().mockImplementation(request => {
      if (request.operation === 'reminderHealth') return Promise.resolve({ notificationStatus: status })
      if (request.operation === 'reminderAdd') return Promise.resolve({ ok: true, id: 'one', review: 'original', notificationStatus: status })
      return Promise.resolve({ ok: true, items: [] })
    })
    render(<WhaleChatScreen bridge={{ ...mockBridge, companionDashboard }} onNavigate={vi.fn()} connected={false}
      notifications={notifications} connect={vi.fn()}/>)
    const field = screen.getByRole('textbox', { name: '输入消息' })
    fireEvent.change(field, { target: { value: '明天上午九点提醒我给猫换水' } })
    expect(await screen.findByRole('button', { name: /通知未开启/ })).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: '保存提醒' }))
    expect(await screen.findByRole('button', { name: '撤销' })).toBeVisible()
    expect(callsFor('reminderAdd')).toHaveLength(1)
    expect(field).toHaveValue('')
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(notifications).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: /开启通知/ }))
    expect(notifications).toHaveBeenCalledWith(true)
    status = 'READY'
    window.dispatchEvent(new Event('whale:notifications-changed'))
    await waitFor(() => expect(screen.queryByText(/通知未开启/)).toBeNull())
    fireEvent.click(screen.getByRole('button', { name: '撤销' }))
    await waitFor(() => expect(screen.queryByRole('button', { name: '撤销' })).toBeNull())
    expect(callsFor('reminderDelete')).toEqual([[{ operation: 'reminderDelete', expected: 'original', id: 'one' }]])
    expect(mockChat).not.toHaveBeenCalled()

    function callsFor(operation: string) {
      return companionDashboard.mock.calls.filter(([request]) => request.operation === operation)
    }
  })

  it('opens the session drawer from the header button', () => {
    render(
      <WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />,
    )

    const listBtn = screen.getByRole('button', { name: /会话列表/ })
    fireEvent.click(listBtn)
    expect(screen.getByRole('complementary', { name: '本地会话管理' })).toBeTruthy()
  })

  it('supports voice recording and auto-speak in main chat', async () => {
    render(
      <WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />,
    )

    fireEvent.click(screen.getByRole('button', { name: '语音输入' }))
    const stopBtn = await screen.findByRole('button', { name: '停止录音并发送' })
    fireEvent.click(stopBtn)

    await waitFor(() => {
      expect(mockChat).toHaveBeenCalledWith(expect.objectContaining({ message: '明早七点半设个闹钟' }))
    })
    await waitFor(() => {
      expect(mockBridge.testVoiceSpeak).not.toHaveBeenCalled()
    })
  })

  it('does not render reasoning saved on an older message', () => {
    window.localStorage.setItem('whale.nativeChatSessions.v2', JSON.stringify([{
      id: 's-old',
      title: '旧对话',
      updatedAt: 1,
      messages: [{
        id: 'a-old',
        role: 'assistant',
        text: '可见回复',
        reasoning: '旧的思考原文不该出现',
        reasoningMs: 1500,
      }],
    }]))
    window.localStorage.setItem('whale.nativeChatActiveSession.v2', 's-old')
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    expect(screen.getByText('可见回复')).toBeTruthy()
    expect(screen.queryByText(/旧的思考原文/)).toBeNull()
    expect(screen.queryByText(/深度思考/)).toBeNull()
  })

  it('shows one status line, hides reasoning, and collapses when the reply streams', async () => {
    const originalRaf = window.requestAnimationFrame
    const originalCancel = window.cancelAnimationFrame
    window.requestAnimationFrame = (cb: FrameRequestCallback) => {
      cb(0)
      return 1
    }
    window.cancelAnimationFrame = () => {}
    let requestId = ''
    let emit: ((event: { requestId: string; sessionId: string; type: string; text?: string; phase?: string }) => void) | null = null
    const bridge = {
      ...mockBridge,
      whaleNativeChat: (req: Parameters<RuntimeBridge['whaleNativeChat']>[0]) => {
        requestId = req.requestId || ''
        return new Promise(() => {})
      },
      addWhaleChatListener: (listener: NonNullable<typeof emit>) => {
        emit = listener
        return Promise.resolve({ remove: () => { emit = null; return Promise.resolve() } })
      },
    } as unknown as RuntimeBridge
    try {
      render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()} />)
      fireEvent.change(screen.getByRole('textbox'), { target: { value: '帮我看看这个网页' } })
      fireEvent.click(screen.getByRole('button', { name: '发送' }))
      expect(await screen.findByText('正在想')).toBeTruthy()
      act(() => {
        emit?.({
          requestId,
          sessionId: 's',
          type: 'reasoning',
          text: '秘密推理不该出现 whale_web_fetch {"url":"x"}',
        })
      })
      expect(screen.queryByText(/秘密推理/)).toBeNull()
      expect(screen.queryByText(/whale_web_fetch/)).toBeNull()
      act(() => {
        emit?.({ requestId, sessionId: 's', type: 'phase', phase: 'web|抓取网页 example.com' })
      })
      expect(screen.getByText('正在读网页')).toBeTruthy()
      expect(screen.queryByText(/example.com/)).toBeNull()
      expect(screen.queryByText(/whale_/)).toBeNull()
      act(() => {
        emit?.({ requestId, sessionId: 's', type: 'delta', text: '这是最终回复' })
      })
      expect(screen.queryByText('正在读网页')).toBeNull()
      expect(screen.queryByText('正在想')).toBeNull()
      expect(screen.getByText(/这是最终回复/)).toBeTruthy()
    } finally {
      window.requestAnimationFrame = originalRaf
      window.cancelAnimationFrame = originalCancel
    }
  })

  it('keeps a later user message above the agent reply that is still streaming', async () => {
    const originalRaf = window.requestAnimationFrame
    const originalCancel = window.cancelAnimationFrame
    const frames = new Map<number, FrameRequestCallback>()
    let frameId = 0
    window.requestAnimationFrame = (cb: FrameRequestCallback) => {
      frameId += 1
      frames.set(frameId, cb)
      return frameId
    }
    window.cancelAnimationFrame = (id: number) => {
      frames.delete(id)
    }
    const flushFrames = () => {
      const queued = [...frames.values()]
      frames.clear()
      queued.forEach(cb => cb(0))
    }
    let requestId = ''
    let emit: ((event: { requestId: string; sessionId: string; type: string; text?: string; phase?: string; level?: 'result'; taskId?: string }) => void) | null = null
    let finish: (result: { reply: string; steps: []; model: string; elapsedMs: number; mode: string }) => void = () => {}
    const steer = vi.fn().mockResolvedValue({ ok: true, steered: true })
    const cancel = vi.fn().mockResolvedValue({ ok: true })
    const bridge = {
      ...mockBridge,
      companionDashboard: vi.fn((request: { operation?: string }) => {
        if (request?.operation === 'workerList') {
          return Promise.resolve({ workers: [{ id: 'w1', title: '整理周报', status: 'running', currentStep: '检索资料' }] })
        }
        return Promise.resolve({})
      }),
      whaleNativeChat: (req: Parameters<RuntimeBridge['whaleNativeChat']>[0]) => {
        requestId = req.requestId || ''
        return new Promise(resolve => { finish = resolve })
      },
      whaleNativeChatSteer: steer,
      whaleNativeChatCancel: cancel,
      addWhaleChatListener: (listener: NonNullable<typeof emit>) => {
        emit = listener
        return Promise.resolve({ remove: () => { emit = null; return Promise.resolve() } })
      },
    } as unknown as RuntimeBridge
    const before = (earlier: Element, later: Element) => {
      expect(earlier.compareDocumentPosition(later) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    }
    try {
      render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()} />)
      expect(await screen.findByText('整理周报')).toBeTruthy()
      fireEvent.change(screen.getByRole('textbox'), { target: { value: '先查天气' } })
      fireEvent.click(screen.getByRole('button', { name: '发送' }))
      expect(await screen.findByText('正在想')).toBeTruthy()
      act(() => {
        emit?.({ requestId, sessionId: 's', type: 'delta', text: '正在查原来的问题' })
        flushFrames()
      })
      const firstUser = screen.getByText('先查天气')
      const earlyReply = screen.getByText(/正在查原来的问题/)
      before(firstUser, earlyReply)

      fireEvent.change(screen.getByRole('textbox'), { target: { value: '那明天呢' } })
      fireEvent.click(screen.getByRole('button', { name: '发送' }))
      const secondUser = await screen.findByText('那明天呢')
      before(firstUser, secondUser)
      before(secondUser, screen.getByText(/正在查原来的问题/))
      expect(steer).toHaveBeenCalledTimes(1)

      act(() => {
        emit?.({ requestId, sessionId: 's', type: 'phase', phase: 'restarting' })
        flushFrames()
      })
      expect(screen.queryByText(/正在查原来的问题/)).toBeNull()

      act(() => {
        emit?.({ requestId, sessionId: 's', type: 'delta', text: '后来补上的回复' })
        emit?.({ requestId, sessionId: 's', type: 'ack', text: '我先确认明天' })
        emit?.({ requestId, sessionId: 's', type: 'progress', text: '核对明天的安排', level: 'result' })
        emit?.({ requestId, sessionId: 's', type: 'task_update', taskId: 'job-9' })
        flushFrames()
      })
      const laterReply = screen.getByText(/后来补上的回复/)
      before(secondUser, laterReply)
      before(secondUser, screen.getByText('我先确认明天'))
      before(secondUser, screen.getByText('核对明天的安排'))
      before(secondUser, screen.getByText('查看后台任务'))
      expect(screen.queryByText(/job-9/)).toBeNull()
      expect(screen.getByText('整理周报')).toBeTruthy()

      fireEvent.change(screen.getByRole('textbox'), { target: { value: '后天也看一下' } })
      fireEvent.click(screen.getByRole('button', { name: '发送' }))
      const thirdUser = await screen.findByText('后天也看一下')
      before(secondUser, thirdUser)
      before(thirdUser, screen.getByText(/后来补上的回复/))
      before(thirdUser, screen.getByText('查看后台任务'))

      fireEvent.click(screen.getByRole('button', { name: '停止生成' }))
      expect(cancel).toHaveBeenCalledWith(expect.objectContaining({ requestId }))
      before(thirdUser, screen.getByText(/后来补上的回复/))

      await act(async () => {
        finish({
          reply: '明天会下雨。',
          steps: [],
          model: 'deepseek-chat',
          elapsedMs: 20,
          mode: 'native_direct_sse',
        })
        await Promise.resolve()
      })
      const finalReply = await screen.findByText(/明天会下雨/)
      before(screen.getByText('先查天气'), screen.getByText('那明天呢'))
      before(screen.getByText('那明天呢'), screen.getByText('后天也看一下'))
      before(screen.getByText('后天也看一下'), finalReply)
      before(screen.getByText('后天也看一下'), screen.getByText('我先确认明天'))
      expect(screen.getByText('整理周报')).toBeTruthy()
      expect(screen.queryByText('正在想')).toBeNull()
    } finally {
      window.requestAnimationFrame = originalRaf
      window.cancelAnimationFrame = originalCancel
    }
  })

  it('does not keep an approval card actionable after the task already finished', async () => {
    seedApproval()
    const dashboard = vi.fn((req: { operation?: string }) => {
      if (req.operation === 'resolveToolApproval') {
        return Promise.resolve({ ok: false, status: 'completed', executed: false })
      }
      return Promise.resolve({})
    })
    render(
      <WhaleChatScreen
        bridge={{ ...mockBridge, companionDashboard: dashboard } as unknown as RuntimeBridge}
        onNavigate={vi.fn()}
      />,
    )
    expect(await screen.findByRole('button', { name: '批准' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: '批准' }))
    expect(await screen.findByText('任务已经结束，这次点击没有再执行。')).toBeTruthy()
    expect(screen.queryByRole('button', { name: '批准' })).toBeNull()
    expect(screen.queryByText('已批准，正在执行。')).toBeNull()
    expect(dashboard).toHaveBeenCalledWith(expect.objectContaining({
      operation: 'resolveToolApproval',
      id: 'ap-1',
      accept: true,
    }))
  })

  it('keeps a missing result visible and lets the user skip it without replaying a task', async () => {
    seedApproval()
    const answer = vi.fn<(req: { operation?: string }) => Promise<unknown>>().mockResolvedValueOnce(undefined)
      .mockResolvedValueOnce({ ok: true, status: 'declined', executed: false })
    const dashboard = vi.fn((req: { operation?: string }) =>
      req.operation === 'resolveToolApproval' ? answer(req) : Promise.resolve({}))
    render(<WhaleChatScreen bridge={{ ...mockBridge, companionDashboard: dashboard } as unknown as RuntimeBridge} onNavigate={vi.fn()} />)
    const approve = await screen.findByRole('button', { name: '批准' })
    expect(screen.queryByRole('button', { name: '重新生成' })).toBeNull()
    expect(screen.queryByRole('button', { name: '复制回复' })).toBeNull()
    fireEvent.click(approve)
    expect(await screen.findByRole('alert')).toHaveTextContent('还没收到回执')
    fireEvent.click(screen.getByRole('button', { name: '先不做' }))
    expect(await screen.findByText('已取消这次操作。')).toBeVisible()
    expect(screen.queryByRole('alert')).toBeNull()
    expect(answer).toHaveBeenCalledTimes(2)
    expect(answer).toHaveBeenLastCalledWith({ operation: 'resolveToolApproval', id: 'ap-1', accept: false })
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('renders just the original card when a receipt arrives twice after switching chats', async () => {
    seedApproval()
    let finish!: (res: unknown) => void
    const answer = vi.fn(() => new Promise(resolve => { finish = resolve }))
    const dashboard = vi.fn((req: { operation?: string }) =>
      req.operation === 'resolveToolApproval' ? answer() : Promise.resolve({}))
    render(<WhaleChatScreen bridge={{ ...mockBridge, companionDashboard: dashboard } as unknown as RuntimeBridge} onNavigate={vi.fn()} />)
    const approve = await screen.findByRole('button', { name: '批准' })
    fireEvent.click(approve)
    fireEvent.click(approve)
    expect(answer).toHaveBeenCalledTimes(1)
    fireEvent.click(screen.getByRole('button', { name: '新对话' }))
    const detail = { outboxKey: 'approval-failed:ap-1', source: 'tool_approval', reply: '打开面板失败' }
    await act(async () => {
      window.dispatchEvent(new CustomEvent('whale:assistant-push', { detail }))
      window.dispatchEvent(new CustomEvent('whale:assistant-push', { detail }))
      finish({ ok: false, status: 'failed', reply: detail.reply })
      await Promise.resolve()
    })
    expect(screen.queryByText(detail.reply)).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '会话列表' }))
    fireEvent.click(await screen.findByText('确认'))
    expect(await screen.findAllByText(detail.reply)).toHaveLength(1)
    expect(screen.queryByRole('button', { name: '批准' })).toBeNull()
    expect(screen.queryByRole('button', { name: '重新生成' })).toBeNull()
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('closes a live approval card when the turn is cancelled', async () => {
    let requestId = ''
    let emit: ((event: { requestId: string; sessionId: string; type: string; approvalId?: string; tool?: string; summary?: string; state?: string }) => void) | null = null
    const bridge = {
      ...mockBridge,
      whaleNativeChat: (req: Parameters<RuntimeBridge['whaleNativeChat']>[0]) => {
        requestId = req.requestId || ''
        emit?.({
          requestId,
          sessionId: 's',
          type: 'approval',
          approvalId: 'ap-9',
          tool: 'whale_share_text',
          summary: '发出去',
        })
        return Promise.resolve({
          reply: '已停止生成。',
          steps: [],
          model: 'deepseek-chat',
          elapsedMs: 20,
          mode: 'native_direct_sse',
          cancelled: true,
          approvals: [{ id: 'ap-9', state: 'cancelled' }],
        })
      },
      addWhaleChatListener: (listener: NonNullable<typeof emit>) => {
        emit = listener
        return Promise.resolve({ remove: () => { emit = null; return Promise.resolve() } })
      },
    } as unknown as RuntimeBridge
    render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()} />)
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '发给小王' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    expect(await screen.findByText('任务已停止，这次确认不再执行。')).toBeTruthy()
    expect(screen.queryByRole('button', { name: '批准' })).toBeNull()
  })

  it('keeps the composer in a dock so the scroll control can sit above the input', () => {
    const { container } = render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    const dock = container.querySelector('.whale-composer-dock')
    expect(dock).toBeTruthy()
    expect(dock?.querySelector('.whale-chat-composer')).toBeTruthy()
    expect(dock?.contains(screen.getByRole('textbox'))).toBe(true)
  })

  const typeMessage = (value: string) => fireEvent.change(screen.getByRole('textbox'), { target: { value } })
  const press = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
  const send = (value: string) => { typeMessage(value); press('发送') }
  const response = { reply: '测试回答', steps: [], model: 'test', elapsedMs: 10, mode: 'native_direct_sse' } as const
  function holdTurn() {
    let finish = () => {}
    mockChat.mockImplementationOnce(() => new Promise(resolve => {
      finish = () => resolve({ ...response, steps: [] })
    }))
    return async () => { await act(async () => { finish(); await Promise.resolve() }) }
  }

  it('isolates drafts and keeps the next prompt on regeneration', async () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    send('第一轮测试')
    await screen.findByText('已收到，正在为你处理。')
    typeMessage('第一份草稿')
    press('重新生成')
    await screen.findByText('已收到，正在为你处理。')
    expect(screen.getByRole('textbox')).toHaveValue('第一份草稿')
    press('会话列表')
    expect(screen.queryByText('新建会话')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '管理' }))
    fireEvent.click(screen.getByText('新建会话'))
    expect(screen.getByRole('textbox')).toHaveValue('')
    typeMessage('第二份草稿')
    press('会话列表')
    fireEvent.click(screen.getByText('第一轮测试'))
    expect(screen.getByRole('textbox')).toHaveValue('第一份草稿')
  })

  it('drains a late failed steer exactly once without consuming the next draft', async () => {
    const finish = holdTurn()
    let rejectSteer = () => {}
    const steer = vi.fn(() => new Promise<{ ok: boolean; steered: boolean }>(resolve => {
      rejectSteer = () => resolve({ ok: true, steered: false })
    }))
    render(<WhaleChatScreen bridge={{ ...mockBridge, whaleNativeChatSteer: steer }} onNavigate={vi.fn()} />)
    send('开始任务')
    send('补充细节')
    typeMessage('保留草稿')
    expect(screen.getByRole('button', { name: '停止生成' })).toBeEnabled()
    await finish()
    expect(mockChat).toHaveBeenCalledTimes(1)
    await act(async () => { rejectSteer(); await Promise.resolve() })
    await waitFor(() => expect(mockChat).toHaveBeenCalledTimes(2))
    expect(mockChat.mock.calls[1][0].message).toBe('补充细节')
    expect(screen.getAllByText('补充细节')).toHaveLength(1)
    expect(screen.getByRole('textbox')).toHaveValue('保留草稿')
  })

  it('queues an image snapshot and restores it on edit', async () => {
    const finish = holdTurn()
    const image = 'data:image/png;base64,QUJD'
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    send('开始任务')
    act(() => { window.dispatchEvent(new CustomEvent('whale-miniapp-ask', { detail: { prompt: '图片测试', image } })) })
    expect(screen.getByText('等待发送')).toBeTruthy()
    await finish()
    await waitFor(() => expect(mockChat).toHaveBeenCalledTimes(2))
    expect(mockChat.mock.calls[1][0].images).toEqual([image])
    fireEvent.click(screen.getAllByRole('button', { name: '编辑重发' })[1])
    press('发送')
    expect(mockChat.mock.calls[2][0].images).toEqual([image])
    await screen.findAllByText('已收到，正在为你处理。')
  })

  it('drops pending follow-ups on stop', async () => {
    const finish = holdTurn()
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    send('开始任务')
    send('取消后不要发')
    press('停止生成')
    await finish()
    expect(mockChat).toHaveBeenCalledTimes(1)
  })

  it('limits documents before upload and restores paths when editing', async () => {
    const dashboard = vi.fn(({ operation, fileName }: { operation: string; fileName?: string }) => Promise.resolve(operation === 'uploadChatFile'
      ? { ok: true, fileName, absolutePath: '/uploads/' + fileName, bytes: 42 } : {}))
    const { container } = render(<WhaleChatScreen
      bridge={{ ...mockBridge, companionDashboard: dashboard } as unknown as RuntimeBridge}
      onNavigate={vi.fn()}
    />)
    const files = Array.from({ length: 5 }, (_, n) => new File(['abc'], n + '.txt', { type: 'text/plain' }))
    fireEvent.change(container.querySelector('input[type=file]')!, { target: { files } })
    await screen.findByText('单次最多附带 4 个文档，已跳过多余文件')
    expect(dashboard.mock.calls.filter(([r]) => r.operation === 'uploadChatFile')).toHaveLength(4)
    send('比较文件')
    await screen.findByText('已收到，正在为你处理。')
    press('编辑重发')
    expect(screen.getByRole('textbox')).toHaveValue('比较文件')
    send('重新比较')
    await waitFor(() => expect(mockChat).toHaveBeenCalledTimes(2))
    const request = mockChat.mock.calls[1][0].message
    expect(request).toContain('/uploads/3.txt')
    expect(request).not.toContain('/uploads/4.txt')
    expect(request).toContain('重新比较')
  })

  it('keeps subsequent turns in place and excludes them from a regeneration', async () => {
    const messages = ['问题甲','回答甲','问题乙','回答乙'].map((text,i) => ({ id:'m'+i, role:i%2?'assistant':'user', text }))
    localStorage.setItem('whale.nativeChatSessions.v2',JSON.stringify([{id:'s1',title:'t',updatedAt:1,messages}]))
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    fireEvent.click(screen.getAllByRole('button',{name:'重新生成'})[0])
    const replacement = await screen.findByText('已收到，正在为你处理。')
    expect(mockChat.mock.calls[0][0].history).toEqual([])
    expect(mockChat.mock.calls[0][0].sessionId).not.toBe('s1')
    expect(replacement.compareDocumentPosition(screen.getByText('问题乙')) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    press('上一版')
    expect(screen.getByText('回答甲')).toBeVisible()
    send('问题丙')
    await waitFor(() => expect(mockChat.mock.calls.at(-1)?.[0].rebuildHistory).toBe(true))
  })

  it('retains old answer on failure and prevents cross-session recording', async () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    send('总结一下')
    await screen.findByText('已收到，正在为你处理。')
    mockChat.mockRejectedValueOnce(new Error('timeout'))
    press('重新生成')
    await waitFor(() => expect(screen.getByRole('button',{name:'重新生成'})).toBeEnabled())
    expect(screen.getByText('已收到，正在为你处理。')).toBeVisible()
    press('语音输入')
    await screen.findByRole('button',{ name:'停止录音并发送' })
    expect(screen.getByRole('button',{name:'新对话'})).toBeDisabled()
  })
})

describe('cross-session composition', () => {
  beforeEach(() => {
    mockChat.mockClear()
    localStorage.clear()
    localStorage.setItem('whale.nativeChatSessions.v2', JSON.stringify([
      { id: 'a', title: '本周计划', updatedAt: 2, messages: [] },
      { id: 'b', title: '春游', updatedAt: 1, messages: [
        { id: 'm', role: 'assistant', text: '西湖 09:00', reasoning: 'hidden', modelText: 'internal' },
      ] },
    ]))
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
  })

  const drawer = () => fireEvent.click(screen.getByRole('button', { name: /会话列表/ }))
  const input = () => screen.getByLabelText<HTMLTextAreaElement>('输入消息')

  it('keeps drafts separate on switch and new chat', () => {
    fireEvent.change(input(), { target: { value: '明早出发' } })
    drawer()
    fireEvent.click(screen.getByRole('button', { name: /春游/ }))
    expect(input().value).toBe('')
    fireEvent.change(input(), { target: { value: '买票' } })
    drawer()
    fireEvent.click(screen.getByRole('button', { name: /本周计划.*草稿/ }))
    expect(input().value).toBe('明早出发')
    drawer()
    fireEvent.click(screen.getByRole('button', { name: '管理' }))
    fireEvent.click(screen.getByRole('button', { name: '新建会话' }))
    expect(input().value).toBe('')
    drawer()
    fireEvent.click(screen.getByRole('button', { name: /春游.*草稿/ }))
    expect(input().value).toBe('买票')
  })

  it('quotes visible content without dispatching a request', () => {
    fireEvent.change(input(), { target: { value: '请安排路线' } })
    drawer()
    fireEvent.click(screen.getByRole('button', { name: '管理' }))
    fireEvent.click(screen.getByRole('button', { name: '引用历史消息' }))
    const search = screen.getByRole('searchbox')
    fireEvent.change(search, { target: { value: '春游 ０９' } })
    fireEvent.click(screen.getByRole('button', { name: /春游.*助手/ }))
    fireEvent.change(search, { target: { value: 'hidden' } })
    expect(screen.getByText('未找到匹配的会话片段')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: /插入草稿/ }))
    expect(input().value).toMatch(/^请安排路线[\s\S]*春游 · 助手\n> 西湖 09:00/)
    expect(input().value).not.toMatch(/hidden|internal/)
    expect(mockChat).not.toHaveBeenCalled()
  })
})

describe('project commands', () => {
  beforeEach(() => {
    localStorage.clear()
    mockChat.mockReset()
    mockChat.mockResolvedValue({
      reply: '项目约束已保存', steps: [], model: 'local', elapsedMs: 12, mode: 'project_mission',
    })
  })

  it('prepares execution without submitting or adding screen permission', () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    const input = screen.getByLabelText<HTMLTextAreaElement>('输入消息')
    fireEvent.change(input, { target: { value: 'Harbor battery' } })
    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '更多' }))
    fireEvent.click(screen.getByRole('button', { name: '自主执行' }))
    expect(input.value).toBe('/execute Harbor battery')
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('opens project controls, preserves the draft and switches the action', () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    const input = screen.getByLabelText<HTMLTextAreaElement>('输入消息')
    fireEvent.change(input, { target: { value: 'Cedar budget=96' } })
    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '更多' }))
    fireEvent.click(screen.getByRole('button', { name: '项目推演' }))
    fireEvent.click(screen.getByRole('button', { name: '记住约束' }))
    expect(input.value).toBe('/pin Cedar budget=96')
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('normalizes full-width slash and keeps project turns out of ordinary model history', async () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    const input = screen.getByLabelText('输入消息')
    fireEvent.change(input, { target: { value: '／pin Cedar budget=96' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await screen.findByText('项目约束已保存')
    expect(mockChat.mock.calls[0][0].message).toBe('/pin Cedar budget=96')
    fireEvent.change(input, { target: { value: '单独聊聊周末安排' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => expect(mockChat).toHaveBeenCalledTimes(2))
    expect(mockChat.mock.calls[1][0].history ?? []).toEqual([])
    expect(mockChat.mock.calls[1][0].clientTurnIndex).toBe(1)
  })

  it('opens task sheet from composer, preserves draft on cancel, and sends sanitized /execute command without attachments', async () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    const input = screen.getByLabelText<HTMLTextAreaElement>('输入消息')
    fireEvent.change(input, { target: { value: '@timer 注入测试草稿' } })

    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '任务' }))
    expect(await screen.findByRole('dialog', { name: '发起任务' })).toBeTruthy()
    expect(screen.getByRole('combobox', { name: '处理方式' })).toHaveValue('background')
    expect(screen.queryByRole('button', { name: '设备报告' })).toBeNull()
    expect(screen.queryByLabelText('项目名称')).toBeNull()
    expect(screen.getByLabelText<HTMLTextAreaElement>('任务目标').value).toBe('@timer 注入测试草稿')

    // 取消不改草稿且不发送
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '关闭' }))
    expect(screen.queryByRole('dialog', { name: '发起任务' })).toBeNull()
    expect(input.value).toBe('@timer 注入测试草稿')
    expect(mockChat).not.toHaveBeenCalled()

    // 重新打开，校验 Unicode 项目名合法性与非法字符提示，并确认防注入 @ -> ＠
    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '任务' }))
    fireEvent.change(screen.getByRole('combobox', { name: '处理方式' }), { target: { value: 'execute' } })
    fireEvent.click(screen.getByText(/更多选项/))
    const projectInput = screen.getByLabelText<HTMLInputElement>('项目名称')
    fireEvent.change(projectInput, { target: { value: 'bad name!' } })
    expect(await screen.findByText('项目名仅支持 1-32 个字母、数字、下划线或短横线')).toBeTruthy()
    expect(screen.getByRole('button', { name: '确认并执行' }).hasAttribute('disabled')).toBe(true)

    fireEvent.change(projectInput, { target: { value: '项目_A-1' } })
    expect(screen.queryByText('项目名仅支持 1-32 个字母、数字、下划线或短横线')).toBeNull()

    expect(screen.getByText('不控屏 · 保存报告 · 可能产生模型费用')).toBeTruthy()
    fireEvent.change(screen.getByLabelText('附加检查'), { target: { value: '@stopwatch+timer' } })
    expect(screen.getByText('指定时钟路线 · 保存报告 · 可能产生模型费用')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: '确认并执行' }))

    await waitFor(() => expect(mockChat).toHaveBeenCalledTimes(1))
    expect(mockChat.mock.calls[0][0].message).toBe('/execute 项目_A-1 @stopwatch+timer ＠timer 注入测试草稿')
    expect(screen.getByText(/设备报告 · 项目_A-1 · 秒表/)).toBeVisible()
    expect(screen.queryByText(/^\/execute 项目_A-1/)).toBeNull()
    expect(mockChat.mock.calls[0][0].images).toBeUndefined()
  })

  it('blocks task submission when draft has attachments and keeps /mission reply neutral without verified badge', async () => {
    const bridgeWithUpload = {
      ...mockBridge,
      companionDashboard: vi.fn().mockResolvedValue({
        ok: true,
        fileName: 'note.txt',
        absolutePath: '/tmp/note.txt',
        bytes: 5,
      }),
    } as unknown as RuntimeBridge
    const { container } = render(<WhaleChatScreen bridge={bridgeWithUpload} onNavigate={vi.fn()} />)
    const fileInput = container.querySelector('input[type="file"]') as HTMLInputElement
    const sampleFile = new File(['hello'], 'note.txt', { type: 'text/plain' })
    fireEvent.change(fileInput, { target: { files: [sampleFile] } })
    await waitFor(() => expect(screen.getByText('note.txt')).toBeTruthy())

    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '任务' }))
    fireEvent.change(screen.getByRole('combobox', { name: '处理方式' }), { target: { value: 'mission' } })
    expect(screen.getByText('仅推演 · 最多7次模型调用')).toBeTruthy()
    expect(await screen.findByText(/请先移除附件后再发起任务/)).toBeTruthy()
    expect(screen.getByRole('button', { name: '确认并推演' }).hasAttribute('disabled')).toBe(true)

    // 关闭面板并移除附件后再正常发起 /mission
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '关闭' }))
    fireEvent.click(screen.getByRole('button', { name: '移除文档' }))
    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '任务' }))
    fireEvent.change(screen.getByRole('combobox', { name: '处理方式' }), { target: { value: 'mission' } })
    expect(screen.getByRole('button', { name: '确认并推演' })).toBeDisabled()
    fireEvent.click(screen.getByRole('button', { name: '梳理步骤与风险' }))
    fireEvent.click(screen.getByRole('button', { name: '确认并推演' }))

    await waitFor(() => expect(mockChat).toHaveBeenCalledTimes(1))
    expect(mockChat.mock.calls[0][0].message).toMatch(/^\/mission Daily /)

    const receiptCard = await screen.findByLabelText('任务执行回执')
    expect(receiptCard.textContent).toContain('推演回复')
    expect(receiptCard.textContent).toContain('Daily')
    expect(receiptCard.textContent).not.toContain('已验证')
    expect(within(receiptCard).getByRole('button', { name: '再次编辑' })).toBeTruthy()
  })

  it('shows live task progress with stop button and isolates task receipt verification from model body', async () => {
    let requestId = ''
    let emit: ((event: { requestId: string; sessionId: string; type: string; text?: string; phase?: string }) => void) | null = null
    let resolveChat!: (val: Awaited<ReturnType<RuntimeBridge['whaleNativeChat']>>) => void
    const cancelMock = vi.fn().mockResolvedValue({ cancelled: true })
    const chatSpy = vi.fn((req: Parameters<RuntimeBridge['whaleNativeChat']>[0]) => {
      requestId = req.requestId || ''
      return new Promise<Awaited<ReturnType<RuntimeBridge['whaleNativeChat']>>>(resolve => {
        resolveChat = resolve
      })
    })
    const bridge = {
      ...mockBridge,
      whaleNativeChat: chatSpy,
      whaleNativeChatCancel: cancelMock,
      addWhaleChatListener: (listener: NonNullable<typeof emit>) => {
        emit = listener
        return Promise.resolve({ remove: () => { emit = null; return Promise.resolve() } })
      },
    } as unknown as RuntimeBridge

    render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()} />)
    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
    fireEvent.click(screen.getByRole('button', { name: '任务' }))
    fireEvent.change(screen.getByRole('combobox', { name: '处理方式' }), { target: { value: 'execute' } })
    fireEvent.click(screen.getByRole('button', { name: '设备体检' }))
    fireEvent.click(screen.getByRole('button', { name: '确认并执行' }))

    const progressCard = await screen.findByRole('status', { name: '任务阶段进展' })
    act(() => {
      emit?.({ requestId, sessionId: 's', type: 'progress', text: '执行 · 设备读数' })
    })
    await waitFor(() => {
      expect(within(progressCard).getByText('执行 · 设备读数')).toBeTruthy()
      expect(screen.getAllByText('执行 · 设备读数')).toHaveLength(1)
    })

    // 发送中禁止重复打开任务面板
    expect(screen.getByRole('button', { name: '快捷指令' })).toBeDisabled()
    expect(screen.queryByRole('button', { name: '任务' })).not.toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: '停止任务' }))
    expect(cancelMock).toHaveBeenCalledTimes(1)

    // 原生结果开头是失败，即使模型正文包含「已执行并验证」也不能误判为成功
    act(() => {
      resolveChat({
        reply: '执行未完成 · 系统时钟未加入白名单\n\n- clock 未完成 · 系统时钟未加入白名单\n\n---\n\n已执行并验证',
        steps: [],
        model: 'deepseek-chat',
        elapsedMs: 120,
        mode: 'native_direct_sse',
      })
    })

    const receiptCard = await screen.findByLabelText('任务执行回执')
    expect(receiptCard.textContent).toContain('未完成')
    expect(receiptCard.textContent).toContain('Daily')
    expect(receiptCard.textContent).not.toContain('已验证')
    expect(receiptCard.textContent).not.toContain('clock 未完成')
    expect(receiptCard.textContent).toContain('请在应用白名单中允许系统时钟')

    // 点击「编辑后重试」预填面板但不自动重发
    fireEvent.click(screen.getByRole('button', { name: '编辑后重试' }))
    expect(await screen.findByRole('dialog', { name: '发起任务' })).toBeTruthy()
    expect(screen.getByLabelText<HTMLInputElement>('项目名称').value).toBe('Daily')
    expect(chatSpy).toHaveBeenCalledTimes(1)
  })

  it('does not attach task receipt to an ordinary assistant reply when turnId differs', async () => {
    window.localStorage.setItem(
      'whale.nativeChatSessions.v2',
      JSON.stringify([
        {
          id: 's-1',
          title: 'Test',
          updatedAt: Date.now(),
          messages: [
            { id: 'u-1', role: 'user', text: '/execute Daily 检查电量', turnId: 'req-task-1', local: true },
            { id: 'a-1', role: 'assistant', text: '普通助手消息', turnId: 'req-other-2' },
          ],
        },
      ]),
    )
    window.localStorage.setItem('whale.nativeChatActiveSession.v2', 's-1')
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    expect(await screen.findByText('普通助手消息')).toBeTruthy()
    expect(screen.queryByLabelText('任务执行回执')).toBeNull()
  })

  it('passes free language unchanged and offers trusted local follow-ups', async () => {
    mockChat.mockResolvedValue({ reply: '评审草稿', steps: [], model: 'test', elapsedMs: 10, mode: 'entrust',
      suggestions: ['brief|0123abcd|查看材料'] })
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    const text = '明天的评审你来操心吧'
    fireEvent.change(screen.getByLabelText('输入消息'), { target: { value: text } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    const button = await screen.findByRole('button', { name: '查看材料' })
    expect(mockChat.mock.calls[0][0].message).toBe(text)
    fireEvent.click(button)
    await waitFor(() => expect(mockChat.mock.calls[1][0].message).toBe('/entrust brief 0123abcd'))
    expect(screen.queryByText(/0123abcd/)).toBeNull()
  })

  it('does not rewrite quick task intent when attachments exist, while steering, or for manual /execute commands', async () => {
    let resolveFirst!: (val: Awaited<ReturnType<RuntimeBridge['whaleNativeChat']>>) => void
    const steerSpy = vi.fn<NonNullable<RuntimeBridge['whaleNativeChatSteer']>>().mockResolvedValue({ ok: true, steered: true })
    const chatSpy = vi.fn<RuntimeBridge['whaleNativeChat']>()
      .mockImplementationOnce(() => new Promise(resolve => { resolveFirst = resolve }))
      .mockResolvedValue({
        reply: '已执行并验证\n\n电量 90%',
        steps: [],
        model: 'deepseek-chat',
        elapsedMs: 40,
        mode: 'native_direct_sse',
      })
    const bridge = {
      ...mockBridge,
      whaleNativeChat: chatSpy,
      whaleNativeChatSteer: steerSpy,
      companionDashboard: vi.fn().mockResolvedValue({
        ok: true,
        fileName: 'note.txt',
        absolutePath: '/tmp/note.txt',
        bytes: 5,
      }),
    } as unknown as RuntimeBridge

    const { container } = render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()} />)
    const input = screen.getByLabelText<HTMLTextAreaElement>('输入消息')

    // 1. 有附件时不触发快速任务意图
    const fileInput = container.querySelector('input[type="file"]') as HTMLInputElement
    fireEvent.change(fileInput, { target: { files: [new File(['hi'], 'note.txt', { type: 'text/plain' })] } })
    await waitFor(() => expect(screen.getByText('note.txt')).toBeTruthy())
    fireEvent.change(input, { target: { value: '手机还剩多少电？' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))

    await waitFor(() => expect(chatSpy).toHaveBeenCalledTimes(1))
    expect(chatSpy.mock.calls[0][0].message).toContain('手机还剩多少电？')
    expect(chatSpy.mock.calls[0][0].message).not.toContain('~quick:status')

    // 2. 发送中插话不触发快速任务意图
    fireEvent.change(input, { target: { value: '帮我看看电量和音量' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => expect(steerSpy).toHaveBeenCalledTimes(1))
    expect(steerSpy.mock.calls[0][0].message).toBe('帮我看看电量和音量')

    act(() => {
      resolveFirst({
        reply: '已结合附件查看。',
        steps: [],
        model: 'deepseek-chat',
        elapsedMs: 50,
        mode: 'native_direct_sse',
      })
    })
    expect(await screen.findByText('已结合附件查看。')).toBeTruthy()

    // 3. 手动 /execute 命令保持原有任务卡行为
    fireEvent.change(input, { target: { value: '/execute Daily 检查电量' } })
    fireEvent.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => expect(chatSpy).toHaveBeenCalledTimes(2))
    expect(chatSpy.mock.calls[1][0].message).toBe('/execute Daily 检查电量')
    const receiptCard = await screen.findByLabelText('任务执行回执')
    expect(receiptCard.textContent).toContain('已验证')
  })
})
