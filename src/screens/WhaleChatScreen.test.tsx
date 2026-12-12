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
