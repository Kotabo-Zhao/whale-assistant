import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { ChatWelcome } from './ChatWelcome'
import { focusOf } from './focus'
import { parseDayBook, type DayEntry } from './daybook'

const empty = { reminders: [], routines: [], tasks: [], errands: [], updates: [], notifications: 'READY' }
const now = new Date(2026, 11, 26, 10, 30).getTime()
const item = (id: string, state: string, at = 0) => ({ id, state, title: id, at })
const pick = (rows: Partial<Record<DayEntry['kind'], unknown[]>>) => focusOf(parseDayBook({ ...empty, ...rows }), now)?.id

describe('personal chat entry', () => {
  beforeEach(() => localStorage.clear())

  it('places a decision before a due item, new research, and a distant appointment', () => {
    const due = item('appointment', 'scheduled', now + 60_000)
    const later = item('reading', 'scheduled', now + 86_400_000)
    const result = item('report', 'result')
    const review = item('check', 'approval')
    expect(pick({ reminders: [due, later], errands: [result, review] })).toBe('check')
    expect(pick({ reminders: [due, later], errands: [result] })).toBe('appointment')
    expect(pick({ reminders: [later], errands: [result] })).toBe('report')
    expect(pick({ reminders: [later], errands: [item('running', 'running')] })).toBe('running')
    expect(pick({ reminders: [item('old', 'delivered', now - 1)], updates: [item('stale', 'open', now - 86_400_000)] })).toBeUndefined()
  })

  function launch(read: RuntimeBridge['companionDashboard']) {
    const props = {
      bridge: { companionDashboard: read } as RuntimeBridge, activeAvatar: 'avatar.png', name: '小满',
      onLocal: vi.fn(), onGuide: vi.fn(), onResume: vi.fn(), onNavigate: vi.fn(), notify: vi.fn(), onPrepare: vi.fn(),
      recent: { id: 'last', title: '整理书单' }, locked: false, shortcutsOpen: false,
    }
    render(<ChatWelcome {...props}/>)
    return props
  }

  it('resumes the right errand and opens local actions without turning them into prompts', async () => {
    const read = vi.fn().mockResolvedValue({ ...empty, errands: [{ ...item('确认预约', 'question'), session: 's2' }] })
    const props = launch(read)
    fireEvent.click(await screen.findByText('确认预约'))
    expect(props.onResume).toHaveBeenCalledWith('s2', '确认预约')
    fireEvent.click(screen.getByText('整理书单'))
    expect(props.onResume).toHaveBeenCalledWith('last')
    fireEvent.click(screen.getByRole('button', { name: '随行控屏' }))
    expect(props.onGuide).toHaveBeenCalledOnce()
    fireEvent.click(screen.getByRole('button', { name: '随手记' }))
    expect(props.onLocal).toHaveBeenCalledWith('note')
    expect(read).toHaveBeenCalledOnce()
    expect(read).toHaveBeenCalledWith(expect.objectContaining({ operation: 'personalOverview' }))
  })

  it('offers a single useful preparation for an upcoming item, without sending a prompt until tapped', async () => {
    const event = item('林场试点评审', 'scheduled', Date.now() + 3600_000)
    const read = vi.fn().mockResolvedValueOnce({ ...empty, reminders: [event] })
      .mockResolvedValue({ ...event, kind: 'reminders', count: 2, label: '现场反馈', text: 'never put the private body on the welcome screen' })
    const props = launch(read)
    const offer = await screen.findByRole('button', { name: /整理要点/ })
    expect(offer).toHaveTextContent('现场反馈 等 2 份')
    expect(screen.queryByText(/never put/)).toBeNull()
    expect(read).toHaveBeenLastCalledWith({ operation: 'personalPreparation' })
    expect(props.onPrepare).not.toHaveBeenCalled()
    fireEvent.click(offer)
    expect(props.onPrepare).toHaveBeenCalledWith(expect.stringContaining('林场试点评审'))
    expect(props.onPrepare).toHaveBeenCalledOnce()
    expect(props.onLocal).not.toHaveBeenCalled()
    expect(props.onNavigate).not.toHaveBeenCalled()
  })

  it('keeps the decision first without hiding preparation for a different appointment', async () => {
    const event = item('林场踏勘会', 'scheduled', Date.now() + 3600_000)
    const overdue = item('漏掉的通知', 'failed', Date.now() - 1000)
    const read = vi.fn().mockResolvedValueOnce({ ...empty, reminders: [event, overdue] })
      .mockResolvedValue({ ...event, kind: 'reminders', count: 1, label: '林场踏勘记录' })
    const props = launch(read)
    const offer = await screen.findByRole('button', { name: /整理要点/ })
    expect(screen.getByText('漏掉的通知')).toBeVisible()
    expect(offer).toHaveTextContent('林场踏勘会')
    fireEvent.click(offer)
    expect(props.onPrepare).toHaveBeenCalledWith(expect.stringContaining('林场踏勘会'))
    expect(props.onPrepare).not.toHaveBeenCalledWith(expect.stringContaining('漏掉的通知'))
  })

  it('uses a count instead of quoting unnamed material', async () => {
    const event = item('林场试点走访', 'open')
    const read = vi.fn().mockResolvedValueOnce({ ...empty, tasks: [event] })
      .mockResolvedValue({ ...event, kind: 'tasks', count: 1, label: '', text: '私人资料不能出现在这里' })
    launch(read)
    expect(await screen.findByRole('button', { name: /整理要点/ })).toHaveTextContent('找到 1 份相关资料')
    expect(screen.queryByText(/私人资料/)).toBeNull()
  })

  it('does not prepare a renamed or closed item with a stale match', async () => {
    const event = item('访谈', 'open')
    const read = vi.fn().mockResolvedValueOnce({ ...empty, tasks: [event] })
      .mockResolvedValue({ ...event, title: '旧标题', kind: 'tasks', count: 2, label: '旧资料' })
    const props = launch(read)
    await waitFor(() => expect(read).toHaveBeenCalledTimes(2))
    expect(screen.queryByRole('button', { name: /整理要点/ })).toBeNull()
    expect(props.onPrepare).not.toHaveBeenCalled()
  })

  it('never claims the day is clear after a partial load and can retry', async () => {
    const read = vi.fn().mockResolvedValueOnce({ ...empty, issues: ['errands'] }).mockResolvedValue(empty)
    const props = launch(read)
    const retry = await screen.findByText(/部分安排/)
    expect(screen.queryByText('今天暂无安排')).toBeNull()
    fireEvent.click(retry)
    fireEvent.click(await screen.findByText('今天暂无安排'))
    expect(props.onNavigate).toHaveBeenCalledWith('agenda')
    expect(props.onLocal).not.toHaveBeenCalled()
  })

  it('preserves the revision when completing a task and shows a lost receipt', async () => {
    const row = { ...item('取件', 'open'), revision: 'version-4' }
    const read = vi.fn<RuntimeBridge['companionDashboard']>().mockResolvedValue({ ...empty, tasks: [row] })
    launch(read)
    fireEvent.click(await screen.findByText('取件'))
    const details = within(screen.getByRole('dialog'))
    read.mockRejectedValueOnce(new Error('unknown'))
    fireEvent.click(details.getByText('标记完成'))
    expect(await details.findByRole('alert')).toHaveTextContent(/先核对/)
    expect(read).toHaveBeenCalledWith({
      operation: 'taskUpdate', id: row.id, expectedState: 'open', expectedRevision: row.revision, state: 'done',
    })
    await waitFor(() => expect(read.mock.calls.filter(([r]) => r.operation === 'taskUpdate')).toHaveLength(1))
  })
})
