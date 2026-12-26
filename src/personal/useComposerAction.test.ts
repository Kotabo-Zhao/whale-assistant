import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { useComposerAction } from './useComposerAction'

const text = '明天下午三点二十五分提醒我带伞'
const start = new Date(2026, 11, 31, 23, 59, 40).getTime()
const created = { ok: true, id: 'one', review: 'original', notificationStatus: 'READY' }

function setup(source = text) {
  const send = vi.fn<RuntimeBridge['companionDashboard']>()
  const options = {
    bridge: { companionDashboard: send } as unknown as RuntimeBridge,
    clear: vi.fn(), review: vi.fn(), enabled: true, en: false, session: 'first', source,
  }
  const hook = renderHook(useComposerAction, { initialProps: options })
  return { ...hook, ...options, send, options }
}

describe('composer previews and receipts', () => {
  beforeEach(() => { vi.useFakeTimers(); vi.setSystemTime(start) })
  afterEach(() => { vi.useRealTimers() })

  it('only adds the visible title and undoes exactly that revision', async () => {
    const { result, send, clear } = setup('待办 买牛奶')
    expect(result.current.label).toBe('添加到待办')
    expect(send).not.toHaveBeenCalled()
    send.mockResolvedValueOnce({ ok: true, id: 'record', revision: 'revision' }).mockResolvedValueOnce({ ok: true })
    await act(async () => { await Promise.all([result.current.save(), result.current.save()]) })
    expect(send).toHaveBeenCalledOnce()
    expect(send).toHaveBeenLastCalledWith({ operation: 'taskAdd', text: '买牛奶' })
    expect(clear).toHaveBeenCalledWith('待办 买牛奶')
    expect(result.current.receipt?.notificationStatus).toBeUndefined()
    await act(() => result.current.undo())
    expect(send).toHaveBeenLastCalledWith({ operation: 'taskDelete', id: 'record', expectedState: 'open', expectedRevision: 'revision' })
    expect(result.current.receipt).toEqual({ ok: true, text: '已撤销待办。', session: 'first' })
  })

  it('does not clear a duplicate or delete the existing item', async () => {
    const { result, send, clear } = setup('把买牛奶加入待办')
    send.mockResolvedValueOnce({ ok: false, code: 'TASK_EXISTS' })
    await act(() => result.current.save())
    expect(result.current.receipt?.text).toContain('已经有')
    expect(clear).not.toHaveBeenCalled()
    await act(() => result.current.undo())
    expect(send).toHaveBeenCalledOnce()
  })

  it('keeps an absolute date over midnight and saves exactly once on a fast double tap', async () => {
    const { result, send, clear, review } = setup()
    expect(result.current.label).toBe('明天 15:25')
    act(() => { vi.advanceTimersByTime(30_000) })
    expect(result.current.label).toBe('今天 15:25')
    expect(send).not.toHaveBeenCalled()
    send.mockResolvedValueOnce(created).mockResolvedValueOnce({ ok: true })
    await act(async () => { await Promise.all([result.current.save(), result.current.save()]) })
    expect(review).not.toHaveBeenCalled()
    expect(send).toHaveBeenCalledOnce()
    expect(send).toHaveBeenLastCalledWith({ operation: 'reminderAdd', text: '带伞', at: new Date(2027, 0, 1, 15, 25).getTime() })
    expect(clear).toHaveBeenCalledWith(text)
    await act(() => result.current.undo())
    expect(send).toHaveBeenLastCalledWith({ operation: 'reminderDelete', id: 'one', expected: 'original' })
    expect(result.current.receipt?.undo).toBeUndefined()
  })

  it('keeps expired previews in the editor instead of switching to a chat message', async () => {
    const { result, send, clear, review } = setup('明天00:01提醒我整理')
    act(() => { vi.advanceTimersByTime(90_000) })
    expect(result.current.label).toContain('时间已过')
    await act(() => result.current.save())
    expect(send).not.toHaveBeenCalled()
    expect(clear).not.toHaveBeenCalled()
    expect(review).toHaveBeenCalledWith(expect.objectContaining({ title: '整理', at: new Date(2027, 0, 1, 0, 1).getTime() }))
  })

  it('counts a relative duration from the actual tap, including seconds', async () => {
    const { result, send } = setup('一个半小时后提醒我去机场')
    act(() => { vi.advanceTimersByTime(95_000) })
    send.mockResolvedValueOnce(created)
    await act(() => result.current.save())
    expect(send).toHaveBeenLastCalledWith({ operation: 'reminderAdd', text: '去机场', at: start + 95_000 + 90 * 60_000 })
    act(() => { vi.advanceTimersByTime(10_001) })
    expect(result.current.receipt).toBeNull()
  })

  it('labels a weekly reminder precisely and cannot undo a changed version', async () => {
    const { result, send } = setup('每周日晚上八点提醒我买菜')
    expect(result.current.label).toBe('每周日 20:00')
    send.mockResolvedValueOnce(created).mockRejectedValueOnce(new Error('changed'))
    await act(() => result.current.save())
    expect(send).toHaveBeenLastCalledWith({ operation: 'recurringAdd', text: '买菜', hour: 20, minute: 0, weekday: 7 })
    await act(() => result.current.undo())
    expect(send).toHaveBeenLastCalledWith({ operation: 'recurringDelete', id: 'one', expected: 'original' })
    expect(result.current.receipt?.ok).toBe(false)
    await act(() => result.current.undo())
    expect(send).toHaveBeenCalledTimes(2)
  })

  it('saves in one tap when notifications are off and exposes the delivery issue with undo', async () => {
    const { result, send, clear, review } = setup()
    send.mockResolvedValueOnce({ ...created, notificationStatus: 'PERMISSION_DENIED' })
    await act(() => result.current.save())
    expect(send).toHaveBeenCalledOnce()
    expect(send).toHaveBeenCalledWith(expect.objectContaining({ operation: 'reminderAdd', text: '带伞' }))
    expect(clear).toHaveBeenCalledWith(text)
    expect(review).not.toHaveBeenCalled()
    expect(result.current.receipt).toMatchObject({ ok: true, notificationStatus: 'PERMISSION_DENIED', undo: { id: 'one' } })
  })

  it('does not submit a stale preview or clear a newer draft', async () => {
    const { result, rerender, send, options, clear } = setup()
    const staleSave = result.current.save
    let pending!: Promise<void>
    rerender({ ...options, source: '记一下车票' })
    await act(staleSave)
    expect(send).not.toHaveBeenCalled()
    expect(clear).not.toHaveBeenCalled()
    send.mockResolvedValueOnce({ ok: true })
    act(() => { pending = result.current.save() })
    rerender({ ...options, session: 'other', source: '记一下车票' })
    await act(() => pending)
    expect(send).toHaveBeenLastCalledWith({ operation: 'knowledgeAdd', text: '车票' })
    expect(clear).not.toHaveBeenCalled()
    expect(result.current.receipt).toBeNull()
  })

  it('honors chat instead, preserves text on lost acknowledgment, and never retries silently', async () => {
    const { result, rerender, send, clear, options } = setup()
    act(() => result.current.dismiss())
    await act(() => result.current.save())
    expect(result.current.draft).toBeNull()
    expect(send).not.toHaveBeenCalled()
    rerender({ ...options, source: '随手记：西门见' })
    send.mockRejectedValueOnce(new Error('offline'))
    await act(() => result.current.save())
    expect(send).toHaveBeenCalledOnce()
    expect(clear).not.toHaveBeenCalled()
    expect(result.current.receipt?.ok).toBe(false)
  })
})
