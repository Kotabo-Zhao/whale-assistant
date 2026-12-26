import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { PlanPage, type AgendaTarget } from './PlanPage'

function setup() {
  const delivered = { id: 'match', title: '带伞', state: 'delivered', at: Date.now() - 90_000, review: 'original' }
  const routine = { ...delivered, title: '拉伸', state: 'scheduled', at: Date.now() + 60_000, review: 'routine' }
  const companionDashboard = vi.fn<RuntimeBridge['companionDashboard']>(request => {
    if (request.operation !== 'personalOverview') return Promise.resolve({ ok: true })
    return Promise.resolve({ reminders: [delivered], routines: [routine], tasks: [], errands: [], updates: [], notifications: 'READY' })
  })
  const bridge = { companionDashboard } as unknown as RuntimeBridge
  const onConsumed = vi.fn()
  const plan = (target?: AgendaTarget) => <PlanPage bridge={bridge} chat={vi.fn()} notifications={vi.fn()}
    onNavigate={vi.fn()} onConsumed={onConsumed} target={target}/>
  return { companionDashboard, plan, onConsumed }
}

describe('reminder notifications', () => {
  it('switches from a timed reminder to one untimed to-do without carrying across a date', async () => {
    const { companionDashboard, plan } = setup()
    render(plan())
    fireEvent.click(screen.getByRole('button', { name: '新建提醒' }))
    const dialog = within(await screen.findByRole('dialog'))
    fireEvent.change(dialog.getByRole('textbox'), { target: { value: '买牛奶' } })
    fireEvent.click(dialog.getByRole('button', { name: '待办' }))
    expect(dialog.queryByLabelText('哪天、几点')).toBeNull()
    expect(dialog.queryByRole('button', { name: '保存提醒' })).toBeNull()
    fireEvent.click(dialog.getByRole('button', { name: '保存待办' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(companionDashboard.mock.calls.map(([req]) => req).filter(req => req.operation !== 'personalOverview'))
      .toEqual([{ operation: 'taskAdd', text: '买牛奶' }])
  })

  it('only reschedules the displayed occurrence, with the latest stored revision', async () => {
    const { companionDashboard, plan, onConsumed } = setup()
    const view = render(plan({ kind: 'reminders', id: 'match' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText('带伞')).toBeVisible()
    expect(onConsumed).toHaveBeenCalledTimes(1)
    view.rerender(plan())
    const earliest = Date.now() + 600_000
    fireEvent.click(dialog.getByRole('button', { name: '10 分钟后再提醒' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    const updates = companionDashboard.mock.calls.map(([req]) => req).filter(req => req.operation !== 'personalOverview')
    expect(updates).toEqual([{ operation: 'reminderMove', id: 'match', text: '带伞', expected: 'original', at: updates[0]?.at }])
    expect(updates[0].at).toBeGreaterThanOrEqual(earliest)
    expect(updates[0].at).toBeLessThanOrEqual(Date.now() + 600_000)
  })

  it('matches by type and ID and does not select a different item when one was removed', async () => {
    const { companionDashboard, plan } = setup()
    const view = render(plan({ kind: 'reminders', id: 'removed' }))
    expect(await screen.findByText(/暂时找不到这条提醒/)).toBeVisible()
    expect(screen.queryByRole('dialog')).toBeNull()
    view.rerender(plan({ kind: 'routines', id: 'match' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText('拉伸')).toBeVisible()
    expect(dialog.queryByText(/10 分钟后/)).toBeNull()
    expect(companionDashboard.mock.calls.every(([req]) => req.operation === 'personalOverview')).toBe(true)
  })

  it('resolves an older to-do by id instead of showing a reminder with the same id', async () => {
    const { plan, companionDashboard } = setup()
    const task = { id: 'match', state: 'open', title: '给猫换水', note: '清洗水碗并更换滤芯', at: Date.now() - 1000, revision: 'r' }
    companionDashboard.mockImplementation(request => Promise.resolve(request.operation === 'personalOverview' ? {
      tasks: request.taskId === task.id ? [task] : [], moreTasks: !request.taskId,
      reminders: [{ ...task, state: 'delivered', title: '不相关的提醒' }], routines: [], errands: [], updates: [],
    } : { ok: true }))
    render(plan({ kind: 'tasks', id: 'match' }))
    const dialog = within(await screen.findByRole('dialog'))
    expect(dialog.getByText(task.title)).toBeVisible()
    expect(dialog.getByText(task.note)).toBeVisible()
    fireEvent.click(dialog.getByRole('button', { name: '标记完成' }))
    await waitFor(() => expect(companionDashboard).toHaveBeenCalledWith({
      operation: 'taskUpdate', id: 'match', state: 'done', expectedState: 'open', expectedRevision: 'r',
    }))
  })

  it('does not replace an unsaved editor when a notification arrives', async () => {
    const { plan, onConsumed } = setup()
    const view = render(plan())
    fireEvent.click(await screen.findByRole('button', { name: '新建提醒' }))
    const input = await screen.findByRole('textbox', { name: '提醒我做什么' })
    fireEvent.change(input, { target: { value: '草稿内容' } })
    view.rerender(plan({ kind: 'reminders', id: 'match' }))
    expect(input).toHaveValue('草稿内容')
    expect(onConsumed).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '关闭' }))
    expect(await screen.findByText('带伞')).toBeVisible()
    expect(onConsumed).toHaveBeenCalledOnce()
  })
})
