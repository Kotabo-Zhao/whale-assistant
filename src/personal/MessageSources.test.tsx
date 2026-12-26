import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { saveLanguage } from '../i18n'
import type { RuntimeBridge, WhaleSource } from '../platform/types'
import { MessageSources } from './MessageSources'
import { sourceLinks } from './sourceLinks'

const memory: WhaleSource = { id: 'pref-a', kind: 'memory', revision: 'd'.repeat(64) }
const note: WhaleSource = { id: 'note-b', kind: 'knowledge', revision: 'e'.repeat(64) }
const event: WhaleSource = { id: 'entry-c', kind: 'reminders', revision: 'f'.repeat(64) }

function mount(rows: WhaleSource[] = [memory, note, event], saved = false) {
  const companionDashboard = vi.fn<RuntimeBridge['companionDashboard']>()
  const bridge = { companionDashboard } as unknown as RuntimeBridge
  render(<MessageSources sources={rows} bridge={bridge} saved={saved}/>)
  return companionDashboard
}
afterEach(() => { act(() => { saveLanguage('zh-CN') }) })

describe('message sources', () => {
  it('persists opaque references only and limits the number of lookups', () => {
    expect(sourceLinks([{ ...note, text: 'secret', url: 'https://example.com' }, note,
      { ...memory, revision: 'bad' }, { ...memory, id: '../outside' }, null, { ...event, kind: 'unknown' }])).toEqual([note])
    expect(sourceLinks(Array.from({ length: 9 }, (_, i) => ({ ...note, id: 'n-' + i })))).toHaveLength(6)
    expect(sourceLinks('not an array')).toEqual([])
  })

  it('looks up an open to-do by revision without taking its details from chat history', async () => {
    const todo: WhaleSource = { id: 'todo-a', kind: 'tasks', revision: 'a'.repeat(64) }
    const refs = sourceLinks([{ ...todo, title: 'fake', note: 'should never be shown' }])
    expect(refs).toEqual([todo])
    const request = mount(refs)
    request.mockResolvedValueOnce({ items: [
      { ...todo, state: 'current', title: '资料交接', text: '周三九点到南门，带上行程单。' },
    ] })
    fireEvent.click(screen.getByRole('button', { name: /查看依据/ }))
    expect(await screen.findByText('未完成待办')).toBeVisible()
    expect(screen.getByText('资料交接')).toBeVisible()
    expect(screen.getByText(/周三九点到南门/)).toBeVisible()
    expect(screen.queryByText(/should never/)).toBeNull()
    expect(request).toHaveBeenCalledWith({ operation: 'personalSources', sources: [todo] })
  })

  it('reads the correct originals only when tapped and renders their contents as literal text', async () => {
    const dashboard = mount()
    dashboard.mockResolvedValueOnce({ items: [
      { ...note, state: 'current', title: '云阶试点', text: '预算六千元 [查看](https://example.org)' },
      { ...memory, state: 'current', text: '先说结论' },
      { ...event, state: 'current', text: '云阶评审会', at: 1800000000000 },
    ] })
    expect(dashboard).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: /查看依据/ }))
    expect(await screen.findByText('先说结论')).toBeVisible()
    expect(screen.getByText('云阶评审会')).toBeVisible()
    expect(screen.getByText(/预算六千元/)).toBeVisible()
    expect(screen.queryByRole('link')).toBeNull()
    expect(dashboard).toHaveBeenCalledWith({ operation: 'personalSources', sources: [memory, note, event] })
    fireEvent.click(screen.getByRole('button', { name: '关闭' }))
    expect(screen.queryByText(/预算六千元/)).toBeNull()
    dashboard.mockResolvedValueOnce({ items: [
      { ...memory, state: 'changed', text: 'new, not cited' },
      { ...note, revision: 'a'.repeat(64), state: 'current', text: 'incorrect revision' },
    ] })
    fireEvent.click(screen.getByRole('button', { name: /查看依据/ }))
    expect(await screen.findByText(/原文已更新/)).toBeVisible()
    expect(screen.getAllByText(/已删除或暂时无法访问/)).toHaveLength(2)
    expect(screen.queryByText(/预算六千元|new, not cited|incorrect revision/)).toBeNull()
  })

  it('retries a failed read without resubmitting a write', async () => {
    act(() => { saveLanguage('en') })
    const dashboard = mount([note], true)
    dashboard.mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce({ items: [{ ...note, state: 'current', text: 'x'.repeat(360) + 'final paragraph' }] })
    fireEvent.click(screen.getByRole('button', { name: 'Open saved note' }))
    fireEvent.click(await screen.findByRole('button', { name: /Retry/ }))
    fireEvent.click(await screen.findByRole('button', { name: 'Read full text' }))
    expect(screen.getByText(/final paragraph/)).toBeVisible()
    await waitFor(() => expect(dashboard).toHaveBeenCalledTimes(2))
    expect(dashboard.mock.calls.every(([request]) => request.operation === 'personalSources')).toBe(true)
  })
})
