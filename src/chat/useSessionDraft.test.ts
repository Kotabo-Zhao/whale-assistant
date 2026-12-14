import { act, renderHook } from '@testing-library/react'
import { expect, it } from 'vitest'
import { useSessionDraft } from './useSessionDraft'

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
