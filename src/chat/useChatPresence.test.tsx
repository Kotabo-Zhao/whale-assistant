import { act, renderHook } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { useChatPresence } from './useChatPresence'

describe('chat visibility while a reminder is due', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('hides immediately on Home, resumes, and stops on a covered or unmounted chat', async () => {
    vi.useFakeTimers()
    const state = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
    const companionDashboard = vi.fn<RuntimeBridge['companionDashboard']>(() => Promise.resolve({ ok: true }))
    const bridge = { companionDashboard } as unknown as RuntimeBridge
    const view = renderHook(({ visible }) => useChatPresence(bridge, visible), { initialProps: { visible: true } })
    const events = () => companionDashboard.mock.calls.map(([req]) => req.visible)
    expect(events()).toEqual([true])
    await act(() => vi.advanceTimersByTimeAsync(60_000))
    expect(events()).toEqual([true, true])
    state.mockReturnValue('hidden')
    document.dispatchEvent(new Event('visibilitychange'))
    await act(() => vi.advanceTimersByTimeAsync(180_000))
    expect(events()).toEqual([true, true, false])
    state.mockReturnValue('visible')
    document.dispatchEvent(new Event('visibilitychange'))
    document.dispatchEvent(new Event('visibilitychange'))
    view.rerender({ visible: false })
    document.dispatchEvent(new Event('visibilitychange'))
    expect(events()).toEqual([true, true, false, true, false])
    view.rerender({ visible: true })
    view.unmount()
    await act(() => vi.advanceTimersByTimeAsync(180_000))
    expect(events()).toEqual([true, true, false, true, false, true, false])
    expect(companionDashboard.mock.calls.every(([req]) => req.operation === 'chatPresence')).toBe(true)
  })
})
