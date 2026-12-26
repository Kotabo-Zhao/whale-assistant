import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { WhaleChatScreen } from '../screens/WhaleChatScreen'
import { workerFrom, workerHighlights, workerList, workerTime } from './workers'
import { WorkerDetail } from './WorkerDetail'

const first = { id: 'task-1', runId: 'version-1', state: 'running', title: '整理周报', canReply: true, canStop: true }
const second = { ...first, id: 'task-2', runId: 'version-2', title: '准备行程' }
const initial = workerFrom(first)!
const chat = vi.fn()
const api = vi.fn<RuntimeBridge['companionDashboard']>()
const bridge = { companionDashboard: api, whaleNativeChat: chat } as unknown as RuntimeBridge
const detail = (drafts = { current: new Map<string, string>() }) => <WorkerDetail initial={initial}
  bridge={bridge} onClose={vi.fn()} changed={vi.fn()} drafts={drafts}/>
const openTask = () => {
  fireEvent.click(screen.getByRole('button', { name: '快捷指令' }))
  fireEvent.click(screen.getByRole('button', { name: '任务' }))
}

beforeEach(() => {
  localStorage.clear()
  api.mockReset()
  chat.mockReset()
})

describe('background task states', () => {
  it('adds a date for older tasks, and no fake timestamp for missing data', () => {
    const day = new Date(2026, 11, 25, 14, 35)
    expect(workerTime(day.getTime(), false, day)).toBe('14:35')
    expect(workerTime(day.getTime(), false, new Date(2026, 11, 26))).toContain('12月25日')
    expect(workerTime(0, true)).toBe('')
  })
  it('prefers terminal states to old questions and ignores duplicate, missing or malformed IDs', () => {
    const rows = workerList({ items: [
      { ...first, updatedAt: 120, attention: '旧问题', stage: 'person/answer', status: 'attention', state: 'cancelled' },
      { ...second, state: 'queued', updatedAt: 2 }, { id: '  ' }, null, { id: 1 },
      { ...second, state: 'running', attention: '去几天', updatedAt: 3 },
      { id: 'task-3', state: 'verifying', runId: 'v', canReply: true, canStop: true },
      { id: 'task-4', state: 'done', updatedAt: 10 }, { id: 'task-5', state: 'completed', updatedAt: 14_999 },
    ] })
    expect(rows.map(row => row.status)).toEqual(['attention', 'verifying', 'completed', 'cancelled', 'completed'])
    expect(rows[1].canReply).toBe(false)
    expect(rows[3]).toMatchObject({ canReply: false, canStop: false, question: '' })
    expect(workerHighlights(rows, 15000).map(row => row.id)).toEqual(['task-2', 'task-3', 'task-5'])
  })

  it('keeps unknown rows read only and never interprets a translated status as an action', () => {
    expect(workerFrom({ id: 'n', state: '处理中', canStop: true, canReply: true })).toMatchObject({
      status: 'unknown', canReply: false, canStop: false,
    })
    expect(workerFrom({ id: 'n', state: 'running', canStop: true, canReply: true })).toMatchObject({
      status: 'running', canReply: false, canStop: false,
    })
  })
})

describe('task detail', () => {
  it('sends an answer only to the displayed job, leaving the chat draft alone', async () => {
    let asked = true
    api.mockImplementation(request => {
      if (request.operation === 'workerList') return Promise.resolve({ workers: [first, second] })
      if (request.operation === 'workerControl') {
        asked = false
        return Promise.resolve({ ok: true })
      }
      return Promise.resolve(request.operation === 'workerDetail' ? { ...first, attention: asked ? '给谁看？' : '' } : {})
    })
    const onNavigate = vi.fn()
    render(<WhaleChatScreen bridge={bridge} onNavigate={onNavigate}/>)
    const input = screen.getByRole('textbox', { name: '输入消息' })
    fireEvent.change(input, { target: { value: '另一条草稿' } })
    fireEvent.click(await screen.findByText('整理周报'))
    const modal = within(await screen.findByRole('dialog', { name: '任务详情' }))
    expect(await modal.findByText('给谁看？')).toBeVisible()
    fireEvent.change(modal.getByRole('textbox'), { target: { value: '给产品组' } })
    fireEvent.click(modal.getByRole('button', { name: '回复' }))
    expect(await modal.findByText('已把补充要求交给这项任务')).toBeVisible()
    expect(api).toHaveBeenCalledWith({ operation: 'workerControl', action: 'add', id: first.id, runId: first.runId, task: '给产品组' })
    expect(modal.getByRole('textbox')).toHaveValue('')
    fireEvent.click(modal.getByRole('button', { name: '关闭' }))
    expect(input).toHaveValue('另一条草稿')
    expect(chat).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '查看全部任务' }))
    expect(onNavigate).toHaveBeenCalledWith('assistant-workers')
  })

  it('retains a failed reply, including when reopening, without sharing it with another task', async () => {
    const drafts = { current: new Map<string, string>() }
    api.mockImplementation(request => Promise.resolve(request.operation === 'workerDetail'
      ? (request.id === first.id ? first : second) : { ok: false }))
    const view = render(detail(drafts))
    await waitFor(() => expect(screen.getByText('停止这项任务')).toBeEnabled())
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '请先列大纲' } })
    fireEvent.click(screen.getByText('发送补充'))
    expect(await screen.findByRole('alert')).toHaveTextContent('任务状态已变化')
    expect(screen.getByRole('textbox')).toHaveValue('请先列大纲')
    view.unmount()
    const next = render(<WorkerDetail initial={workerFrom(second)!} bridge={bridge} onClose={vi.fn()} changed={vi.fn()} drafts={drafts}/>)
    await waitFor(() => expect(screen.getByText('停止这项任务')).toBeEnabled())
    expect(screen.getByRole('textbox')).toHaveValue('')
    next.unmount()
    render(detail(drafts))
    await waitFor(() => expect(screen.getByText('停止这项任务')).toBeEnabled())
    expect(screen.getByRole('textbox')).toHaveValue('请先列大纲')
  })

  it('keeps the reply under the real run ID when the first receipt had only a task ID', async () => {
    const drafts = { current: new Map<string, string>() }
    const pending = workerFrom({ id: first.id, state: 'queued', pending: true })!
    api.mockResolvedValue(first)
    const view = render(<WorkerDetail initial={pending} bridge={bridge} onClose={vi.fn()} changed={vi.fn()} drafts={drafts}/>)
    fireEvent.change(await screen.findByRole('textbox'), { target: { value: '只要一页' } })
    view.unmount()
    render(detail(drafts))
    await waitFor(() => expect(screen.getByText('停止这项任务')).toBeEnabled())
    expect(screen.getByRole('textbox')).toHaveValue('只要一页')
  })

  it('never submits a stale reply to a different generation of the same task', async () => {
    api.mockResolvedValue({ ...first, runId: 'next-version' })
    render(detail())
    expect(await screen.findByRole('alert')).toHaveTextContent('重新开始')
    expect(screen.getByText('停止这项任务')).toBeDisabled()
    expect(api).not.toHaveBeenCalledWith(expect.objectContaining({ operation: 'workerControl' }))
  })

  it('does not send two stops and displays partial output when the worker confirms', async () => {
    let complete: (r: Record<string, unknown>) => void = () => {}
    const pending = new Promise<Record<string, unknown>>(resolve => { complete = resolve })
    api.mockResolvedValueOnce(first).mockReturnValueOnce(pending)
      .mockResolvedValue({ ...first, state: 'cancelled', output: '第一章已经整理完。' })
    render(detail())
    const stop = screen.getByText('停止这项任务')
    await waitFor(() => expect(stop).toBeEnabled())
    fireEvent.click(stop)
    fireEvent.click(stop)
    expect(api).toHaveBeenCalledTimes(2)
    await act(async () => { complete({ ok: true }); await pending })
    expect(await screen.findByText('第一章已经整理完。')).toBeVisible()
    expect(screen.queryByText('停止这项任务')).toBeNull()
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(api).toHaveBeenCalledWith({ operation: 'workerControl', action: 'cancel', task: '', id: first.id, runId: first.runId })
  })
})

describe('creating a task', () => {
  it('uses the complete original request for editing a finished task without dispatching it', async () => {
    const goal = '帮我按顺序整理出差清单，包含会议资料、行李、火车票和目的地的天气。\n用清单形式呈现。'
    const row = { ...first, title: '整理出差清单', state: 'completed', updatedAtMs: Date.now() }
    api.mockImplementation(request => Promise.resolve(request.operation === 'workerList'
      ? { items: [row] } : { ...row, userRequest: goal, output: '结果摘要' }))
    render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()} />)
    const draft = screen.getByRole('textbox', { name: '输入消息' })
    fireEvent.change(draft, { target: { value: '另一项草稿' } })
    fireEvent.click(await screen.findByText('整理出差清单'))
    fireEvent.click(await screen.findByText('查看原始要求'))
    expect(screen.getByText(/火车票/)).toBeVisible()
    fireEvent.click(screen.getByText('编辑为新任务'))
    expect(screen.getByLabelText('任务目标')).toHaveValue(goal)
    expect(draft).toHaveValue('另一项草稿')
    expect(api).not.toHaveBeenCalledWith(expect.objectContaining({ operation: 'workerSubmit' }))
  })
  it('requires a real receipt, forwards the precise goal once, and clears the matching draft only on success', async () => {
    let seen = 0
    const goal = '检查第一段\n第二段保持原样'
    api.mockImplementation(request => {
      if (request.operation === 'workerSubmit') return Promise.resolve(++seen === 1 ? {} : { commandId: first.id })
      if (request.operation === 'workerDetail') return Promise.resolve(first)
      return Promise.resolve({ items: [] })
    })
    render(<WhaleChatScreen bridge={bridge} onNavigate={vi.fn()}/>)
    const draft = screen.getByRole('textbox', { name: '输入消息' })
    fireEvent.change(draft, { target: { value: goal } })
    openTask()
    expect(screen.getByLabelText('任务目标')).toHaveValue(goal)
    fireEvent.click(screen.getByText('开始后台处理'))
    expect(await screen.findByRole('alert')).toHaveTextContent('回执')
    expect(draft).toHaveValue(goal)
    expect(screen.getByLabelText('任务目标')).toHaveValue(goal)
    const start = screen.getByText('开始后台处理')
    fireEvent.click(start)
    fireEvent.click(start)
    expect(await screen.findByRole('dialog', { name: '任务详情' })).toBeVisible()
    expect(draft).toHaveValue('')
    expect(seen).toBe(2)
    expect(api).toHaveBeenCalledWith({ operation: 'workerSubmit', task: goal, mode: 'create' })
    expect(chat).not.toHaveBeenCalled()
  })

  it('recovers the unsent task after connecting and leaves unrelated chat text in place', async () => {
    api.mockResolvedValue({ items: [] })
    const connect = vi.fn()
    const props = { bridge, onNavigate: vi.fn(), connect }
    const view = render(<WhaleChatScreen {...props} connected={false}/>)
    const draft = screen.getByRole('textbox', { name: '输入消息' })
    fireEvent.change(draft, { target: { value: '保留原草稿' } })
    view.rerender(<WhaleChatScreen {...props} request={{ panel: 'task' }} connected={false}/>)
    const task = await screen.findByLabelText('任务目标')
    expect(task).toHaveValue('')
    fireEvent.change(task, { target: { value: '整理今日行程' } })
    fireEvent.click(within(screen.getByRole('dialog')).getByText('连接模型'))
    expect(connect).toHaveBeenCalledOnce()
    view.rerender(<WhaleChatScreen {...props} connected/>)
    expect(await screen.findByLabelText('任务目标')).toHaveValue('整理今日行程')
    expect(draft).toHaveValue('保留原草稿')
    expect(api).not.toHaveBeenCalledWith(expect.objectContaining({ operation: 'workerSubmit' }))
    expect(chat).not.toHaveBeenCalled()
  })
})
