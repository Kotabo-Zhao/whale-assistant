import { act, renderHook, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { invalidateDayBook, readDayBook, useDayBook } from './useDayBook'

const empty = { reminders: [], routines: [], tasks: [], errands: [], updates: [], notifications: 'READY' }
const makeBridge = (read: RuntimeBridge['companionDashboard']) => ({ companionDashboard: read }) as RuntimeBridge

afterEach(() => vi.useRealTimers())

it('shares pending work and reuses a short-lived snapshot across Home and Plan', async () => {
  vi.useFakeTimers()
  const request = vi.fn().mockResolvedValue(empty)
  const bridge = makeBridge(request)
  const first = readDayBook(bridge)
  expect(readDayBook(bridge)).toBe(first)
  expect((await first).book.issues).toEqual([])
  await readDayBook(bridge)
  expect(request).toHaveBeenCalledOnce()
  vi.advanceTimersByTime(8_001)
  await readDayBook(bridge)
  expect(request).toHaveBeenCalledTimes(2)
})

it('does not overwrite a newer reminder after a slow stale read completes', async () => {
  let resolve!: (value: typeof empty) => void
  const pending = new Promise<typeof empty>(done => { resolve = done })
  const request = vi.fn().mockReturnValueOnce(pending).mockResolvedValue({
    ...empty, reminders: [{ id: 'r', title: 'Study', at: 999 }], quietStart: 0, quietEnd: 420,
  })
  const bridge = makeBridge(request)
  const old = readDayBook(bridge)
  invalidateDayBook(bridge)
  const fresh = await readDayBook(bridge)
  resolve(empty)
  await old
  expect(await readDayBook(bridge)).toBe(fresh)
  expect(fresh.book.entries[0].title).toBe('Study')
  expect(fresh.book.quietStart).toBe(0)
  expect(request).toHaveBeenCalledTimes(2)
})

it('retries a failed load and isolates data across bridges', async () => {
  const request = vi.fn().mockRejectedValueOnce(new Error('offline')).mockResolvedValue(empty)
  const bridge = makeBridge(request)
  await expect(readDayBook(bridge)).rejects.toThrow('offline')
  await readDayBook(bridge)
  await readDayBook(makeBridge(request))
  expect(request).toHaveBeenCalledTimes(3)
})

it('refreshes on a quick return from the background and coalesces focus with visibility', async () => {
  const request = vi.fn().mockResolvedValueOnce(empty).mockResolvedValue({
    ...empty, reminders: [{ id: 'new', title: 'Review', at: 999 }],
  })
  const bridge = makeBridge(request)
  const visibility = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
  const { result, unmount } = renderHook(() => useDayBook(bridge))
  try {
    await waitFor(() => expect(result.current.book?.entries).toHaveLength(0))
    act(() => {
      visibility.mockReturnValue(true)
      document.dispatchEvent(new Event('visibilitychange'))
      window.dispatchEvent(new Event('whale:assistant-push'))
    })
    expect(request).toHaveBeenCalledTimes(1)
    act(() => {
      visibility.mockReturnValue(false)
      document.dispatchEvent(new Event('visibilitychange'))
      window.dispatchEvent(new Event('focus'))
    })
    await waitFor(() => expect(result.current.book?.entries[0]?.title).toBe('Review'))
    expect(request).toHaveBeenCalledTimes(2)
  } finally {
    unmount()
    visibility.mockRestore()
  }
})
