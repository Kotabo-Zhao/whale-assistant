import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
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
      before(secondUser, screen.getByText('后台任务 job-9'))
      expect(screen.getByText('整理周报')).toBeTruthy()

      fireEvent.change(screen.getByRole('textbox'), { target: { value: '后天也看一下' } })
      fireEvent.click(screen.getByRole('button', { name: '发送' }))
      const thirdUser = await screen.findByText('后天也看一下')
      before(secondUser, thirdUser)
      before(thirdUser, screen.getByText(/后来补上的回复/))
      before(thirdUser, screen.getByText('后台任务 job-9'))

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
    fireEvent.click(screen.getByRole('button', { name: '新建会话' }))
    expect(input().value).toBe('')
    drawer()
    fireEvent.click(screen.getByRole('button', { name: /春游.*草稿/ }))
    expect(input().value).toBe('买票')
  })

  it('quotes visible content without dispatching a request', () => {
    fireEvent.change(input(), { target: { value: '请安排路线' } })
    drawer()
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
    fireEvent.click(screen.getByRole('button', { name: '自主执行' }))
    expect(input.value).toBe('/execute Harbor battery')
    expect(mockChat).not.toHaveBeenCalled()
  })

  it('opens project controls, preserves the draft and switches the action', () => {
    render(<WhaleChatScreen bridge={mockBridge} onNavigate={vi.fn()} />)
    const input = screen.getByLabelText<HTMLTextAreaElement>('输入消息')
    fireEvent.change(input, { target: { value: 'Cedar budget=96' } })
    fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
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
})
