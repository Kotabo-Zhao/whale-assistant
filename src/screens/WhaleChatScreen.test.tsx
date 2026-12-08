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
})
