import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge, WhaleNativeChatStep } from '../platform/types'
import { MemoryReview } from './MemoryReview'

const id = '35151eeb-4f16-4a5f-a29f-c612b2a5600c'
const revision = 'd'.repeat(64)
const step: WhaleNativeChatStep = {
  tool: 'whale_memory_save', label: '记忆待确认', detail: id, ok: true, durationMs: 12,
  memory: { pending: true, existing: false, revision },
}

describe('memory review in chat', () => {
  it('approves exactly the on-screen correction, once, with the original revision', async () => {
    const dashboard = vi.fn().mockResolvedValueOnce({ state: 'pending', text: '只看汇总' })
      .mockResolvedValueOnce({ state: 'confirmed' })
    const bridge = { companionDashboard: dashboard } as unknown as RuntimeBridge
    render(<MemoryReview bridge={bridge} steps={[step, step]} manage={vi.fn()}/>)
    expect(await screen.findByText('只看汇总')).toBeVisible()
    expect(screen.queryByText('已记住')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '修改' }))
    const input = screen.getByRole('textbox', { name: '修改记忆' })
    fireEvent.change(input, { target: { value: '  ' } })
    expect(screen.getByRole('button', { name: '确认记住' })).toBeDisabled()
    fireEvent.change(input, { target: { value: ' 先看汇总和截止时间 ' } })
    const confirm = screen.getByRole('button', { name: '确认记住' })
    fireEvent.click(confirm)
    fireEvent.click(confirm)
    expect(await screen.findByText('已记住')).toBeVisible()
    expect(dashboard.mock.calls).toEqual([
      [{ operation: 'personalMemory', action: 'read', id, revision }],
      [{ operation: 'personalMemory', action: 'approve', id, revision, text: '先看汇总和截止时间' }],
    ])
  })

  it('does not approve a stale record or infer a pending state from a tool label', async () => {
    const dashboard = vi.fn().mockResolvedValue({ state: 'unavailable', text: 'changed material' })
    const bridge = { companionDashboard: dashboard } as unknown as RuntimeBridge
    render(<MemoryReview bridge={bridge} steps={[{ ...step, memory: undefined }, { ...step, ok: false },
      { ...step, detail: 'invented' }, step]} manage={vi.fn()}/>)
    expect(await screen.findByText('这条记忆已更改或移除')).toBeVisible()
    expect(screen.queryByRole('button', { name: '确认记住' })).toBeNull()
    expect(screen.queryByText('changed material')).toBeNull()
    expect(dashboard).toHaveBeenCalledOnce()
  })

  it('shows both versions and lets the owner retain their original preference', async () => {
    const dashboard = vi.fn().mockResolvedValueOnce({ state: 'pending', previous: '优先过道座位', text: '改为靠窗座位' })
      .mockResolvedValueOnce({ state: 'dismissed' })
    const bridge = { companionDashboard: dashboard } as unknown as RuntimeBridge
    render(<MemoryReview bridge={bridge} steps={[step]} manage={vi.fn()}/>)
    expect(await screen.findByText(/优先过道座位/)).toBeVisible()
    expect(screen.getByText('改为靠窗座位')).toBeVisible()
    expect(screen.getByRole('button', { name: '确认更新' })).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: '保留原来的' }))
    expect(await screen.findByText('已放弃这条记忆')).toBeVisible()
    expect(dashboard).toHaveBeenLastCalledWith({ operation: 'personalMemory', action: 'dismiss', id, revision })
  })

  it('discards only the pending item selected by the user', async () => {
    const dashboard = vi.fn().mockResolvedValueOnce({ state: 'pending', text: '过时的偏好' })
      .mockResolvedValueOnce({ state: 'dismissed' })
    const bridge = { companionDashboard: dashboard } as unknown as RuntimeBridge
    render(<MemoryReview bridge={bridge} steps={[step]} manage={vi.fn()}/>)
    fireEvent.click(await screen.findByRole('button', { name: '不用记' }))
    await waitFor(() => expect(dashboard).toHaveBeenLastCalledWith({ operation: 'personalMemory', action: 'dismiss', id, revision }))
    expect(screen.queryByText('过时的偏好')).toBeNull()
  })
})
