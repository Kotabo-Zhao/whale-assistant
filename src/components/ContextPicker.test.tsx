import { fireEvent, render, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { ContextPicker } from './ContextPicker'

function setup() {
  const sessions = Array.from({ length: 7 }, (_, i) => ({
    id: String(i), updatedAt: i, title: '记录' + i,
    messages: [{ id: 'm', role: 'user' as const, text: '正文' + i }],
  }))
  const onInsert = vi.fn()
  const onClose = vi.fn()
  render(<ContextPicker sessions={sessions} activeId="0" onInsert={onInsert} onClose={onClose} />)
  return { onInsert, onClose }
}

const click = (name: RegExp) => fireEvent.click(screen.getByRole('button', { name }))

it('reviews in selection order and restores the search on last removal', () => {
  setup()
  click(/记录1/)
  fireEvent.change(screen.getByRole('searchbox'), { target: { value: '正文5' } })
  click(/记录5/)
  click(/^查看已选/)
  expect(screen.getAllByText(/^正文/).map(node => node.textContent)).toEqual(['正文1', '正文5'])
  click(/记录5/)
  click(/记录1/)
  expect(screen.getByRole<HTMLInputElement>('searchbox').value).toBe('正文5')
  expect(screen.queryByText('正文1')).toBeNull()
})

it('limits selection to six and cancels without inserting', () => {
  const { onInsert, onClose } = setup()
  for (let i = 0; i < 7; i++) click(new RegExp('记录' + i))
  expect(screen.getByText('最多可同时选择 6 条上下文')).toBeTruthy()
  click(/清空已选/)
  expect(screen.getByRole('button', { name: /插入草稿/ })).toBeDisabled()
  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' })
  expect(onClose).toHaveBeenCalledOnce()
  expect(onInsert).not.toHaveBeenCalled()
})
