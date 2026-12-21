import { act, renderHook } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { useVisiblePoll } from './useVisiblePoll'

describe('后台状态读取', () => {
  afterEach(() => { vi.useRealTimers() })

  it('切页与回到前台合并刷新，不随输入重启，也不会漏掉最后一次刷新', async () => {
    vi.useFakeTimers({ toFake: ['performance', 'setTimeout', 'clearTimeout'] })
    const read = vi.fn(() => Promise.resolve())
    const view = renderHook(({ visible }) => useVisiblePoll(visible, 4000, () => read()), { initialProps: { visible: true } })
    expect(read).toHaveBeenCalledTimes(1)
    await act(() => vi.advanceTimersByTimeAsync(150))
    view.rerender({ visible: false })
    view.rerender({ visible: true })
    view.rerender({ visible: true })
    window.dispatchEvent(new Event('focus'))
    document.dispatchEvent(new Event('visibilitychange'))
    await act(() => vi.advanceTimersByTimeAsync(1349))
    expect(read).toHaveBeenCalledTimes(1)
    await act(() => vi.advanceTimersByTimeAsync(1))
    expect(read).toHaveBeenCalledTimes(2)
    await act(() => vi.advanceTimersByTimeAsync(4000))
    expect(read).toHaveBeenCalledTimes(3)
    view.rerender({ visible: false })
    window.dispatchEvent(new Event('focus'))
    await act(() => vi.advanceTimersByTimeAsync(5000))
    expect(read).toHaveBeenCalledTimes(3)
    view.rerender({ visible: true })
    expect(read).toHaveBeenCalledTimes(4)
    view.unmount()
    await act(() => vi.advanceTimersByTimeAsync(5000))
    expect(read).toHaveBeenCalledTimes(4)
  })

  it('上一次读取较慢时避免并行覆盖结果', async () => {
    vi.useFakeTimers({ toFake: ['performance', 'setTimeout', 'clearTimeout'] })
    let finish!: () => void
    const read = vi.fn(() => new Promise<void>(resolve => { finish = resolve }))
    const view = renderHook(() => useVisiblePoll(true, 4000, read))
    await act(() => vi.advanceTimersByTimeAsync(9000))
    window.dispatchEvent(new Event('focus'))
    expect(read).toHaveBeenCalledTimes(1)
    finish()
    await act(() => vi.advanceTimersByTimeAsync(4000))
    expect(read).toHaveBeenCalledTimes(2)
    view.unmount()
    finish()
  })
})
