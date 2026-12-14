import { describe, expect, it } from 'vitest'
import { appendExcerpts, findExcerpts } from './excerpts'

describe('local quotes', () => {
  const messages = [
    { id: '1', role: 'user' as const, text: 'Coffee\nTable', submitText: '/private/document' },
    { id: '2', role: 'assistant' as const, text: 'error', error: true },
    { id: '3', role: 'assistant' as const, text: 'ok', local: true },
    { id: '4', role: 'assistant' as const, text: '   ' },
  ]
  const sessions = [
    { id: 'old', title: '旧版', updatedAt: 1, messages },
    { id: 'new', title: '新版', updatedAt: 2, messages },
  ]

  it('uses session-scoped identities, newest first, without mutating history', () => {
    const hits = findExcerpts(sessions, 'old', 'ＣＯＦＦＥＥ table')
    expect(hits.map(hit => hit.current)).toEqual([false, true])
    expect(new Set(hits.map(hit => hit.key)).size).toBe(2)
    expect(sessions[0].id).toBe('old')
    expect(findExcerpts(sessions, 'new', '旧版 table')).toHaveLength(1)
  })

  it('omits hidden metadata, errors and confirmations and quotes every line', () => {
    expect(findExcerpts(sessions, 'old', 'private')).toEqual([])
    const hits = findExcerpts(sessions, 'new', '')
    expect(hits).toHaveLength(2)
    expect(appendExcerpts('draft', hits.reverse())).toMatch(/draft\n\n.*\n> \[1\] 旧版 · 我\n> Coffee\n> Table\n\n> \[2\] 新版/)
    expect(appendExcerpts('draft', [])).toBe('draft')
  })
})
