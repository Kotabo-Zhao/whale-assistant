import { act, renderHook } from '@testing-library/react'
import { expect, it } from 'vitest'
import { useSessionDraft } from './useSessionDraft'

it('hydrates both 1.0.0 drafts once without restoring sent text on session changes', () => {
  const saved = { a: '一号草稿', b: '二号草稿' }
  const { result, rerender } = renderHook((id: string) =>
    useSessionDraft([{ id: 'a' }, { id: 'b' }], id, '', saved), { initialProps: 'a' })
  expect(result.current[0]).toBe('一号草稿')
  act(() => result.current[1](''))
  rerender('b')
  expect(result.current[0]).toBe('二号草稿')
  rerender('a')
  expect(result.current[0]).toBe('')
  expect(saved.a).toBe('一号草稿')
})

it('routes late uploads to the source and forgets deleted sessions', () => {
  const { result, rerender } = renderHook(({ id, ids }) => useSessionDraft<string[]>(ids.map(key => ({ id: key })), id, []),
    { initialProps: { id: 'a', ids: ['a', 'b'] } })
  const finishUpload = result.current[1]
  rerender({ id: 'b', ids: ['a', 'b'] })
  act(() => finishUpload(prev => [...prev, 'attachment']))
  expect(result.current[0]).toEqual([])
  rerender({ id: 'a', ids: ['a', 'b'] })
  expect(result.current[0]).toEqual(['attachment'])
  rerender({ id: 'b', ids: ['b'] })
  expect(result.current[2].has('a')).toBe(false)
})
