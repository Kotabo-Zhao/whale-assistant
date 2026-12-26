import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { dayPreview } from '../platform/dayPreview'
import { TodoList } from './TodoList'

function setup(request = dayPreview()) {
  const companionDashboard = vi.fn(request)
  const bridge = { companionDashboard } as unknown as RuntimeBridge
  render(<TodoList bridge={bridge}/>)
  return { companionDashboard, input: screen.getByRole('textbox', { name: '添加待办' }) }
}

it('shows the saved note after opening a conversational to-do', async () => {
  setup(() => Promise.resolve({ items: [{
    id: 'travel', state: 'open', sourceKind: 'conversation', text: '出差报销材料',
    note: '请保留行程单和发票', revision: 'b'.repeat(64),
  }] }))
  fireEvent.click(await screen.findByText('出差报销材料'))
  expect(await screen.findByText('请保留行程单和发票')).toBeVisible()
})

it('adds, completes and reopens the same to-do without inventing evidence or alerts', async () => {
  const { companionDashboard, input } = setup()
  await screen.findByText('还没有待办')
  fireEvent.change(input, { target: { value: '买牛奶' } })
  const add = screen.getByRole('button', { name: '保存待办' })
  fireEvent.click(add)
  fireEvent.click(add)
  const item = await screen.findByRole('article', { name: '买牛奶' })
  expect(input).toHaveValue('')
  expect(companionDashboard.mock.calls.filter(([req]) => req.operation === 'taskAdd')).toHaveLength(1)
  expect(item).not.toHaveTextContent('通知整理')
  fireEvent.click(within(item).getByRole('button', { name: '完成' }))
  fireEvent.click(await within(item).findByRole('button', { name: '恢复待办' }))
  await within(item).findByRole('button', { name: '完成' })
  const writes = companionDashboard.mock.calls.map(([req]) => req).filter(req => req.operation === 'taskUpdate')
  expect(writes.map(req => req.state)).toEqual(['done', 'open'])
  expect(writes[0].id).toBe(writes[1].id)
  expect(writes[0].expectedRevision).not.toBe(writes[1].expectedRevision)
  expect(companionDashboard.mock.calls.some(([req]) => req.operation === 'reminderHealth')).toBe(false)
  fireEvent.change(input, { target: { value: '买牛奶' } })
  fireEvent.click(add)
  await screen.findByText('待办里已经有这一项了。')
  expect(input).toHaveValue('买牛奶')
  expect(screen.getAllByRole('article')).toHaveLength(1)
})

it('discards a delayed search after the next result and keeps the unfinished add field', async () => {
  const records = [...Array(7).keys()].map(n => ({ text: '周末任务 ' + n, id: String(n), revision: 'a'.repeat(64), state: 'open' }))
  let resolveOld!: (result: Record<string, unknown>) => void
  const { input, companionDashboard } = setup(req => {
    if (req.query === '旧') return new Promise(resolve => { resolveOld = resolve })
    return Promise.resolve({ items: req.query === '新' ? [records[1]] : records })
  })
  await screen.findByText('周末任务 6')
  fireEvent.change(input, { target: { value: '未写完' } })
  fireEvent.click(screen.getByRole('button', { name: '搜索待办' }))
  const query = screen.getByRole('searchbox')
  fireEvent.change(query, { target: { value: '旧' } })
  await waitFor(() => expect(companionDashboard).toHaveBeenCalledWith(expect.objectContaining({ query: '旧', offset: 0 })))
  fireEvent.change(query, { target: { value: '新' } })
  await screen.findByText('周末任务 1')
  await act(async () => {
    resolveOld({ items: [records[5]] })
    await Promise.resolve()
  })
  expect(screen.queryByText('周末任务 5')).toBeNull()
  expect(screen.getAllByRole('article')).toHaveLength(1)
  fireEvent.click(screen.getByRole('button', { name: '关闭搜索' }))
  expect(screen.getByRole('textbox', { name: '添加待办' })).toHaveValue('未写完')
  await screen.findByText('周末任务 6')
})

it('keeps the first unseen task when marking an earlier task done moves it to a later page', async () => {
  const records = ['今天', '明天', '周五'].map((text, i) => ({ text, id: String(i), revision: 'a'.repeat(64), state: 'open' }))
  setup(req => {
    if (req.operation === 'taskUpdate') {
      const first = records.shift()!
      records.push({ ...first, state: 'done', revision: 'b'.repeat(64) })
      return Promise.resolve({ ok: true, revision: 'b'.repeat(64) })
    }
    const offset = Number(req.offset)
    return Promise.resolve({
      items: records.slice(offset, offset + 2),
      nextOffset: offset + 2 < records.length ? offset + 2 : null,
    })
  })
  const first = await screen.findByRole('article', { name: '今天' })
  fireEvent.click(within(first).getByRole('button', { name: '完成' }))
  await within(first).findByRole('button', { name: '恢复待办' })
  fireEvent.click(screen.getByRole('button', { name: '加载更多' }))
  await screen.findByText('周五')
  expect(screen.getAllByRole('article')).toHaveLength(3)
  expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull()
})
