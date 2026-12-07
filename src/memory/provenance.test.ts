import { describe, expect, it } from 'vitest'
import { explainMemory } from './provenance'

describe('explainMemory', () => {
  it('keeps inferred memories off external actions and expires user-said ones', () => {
    const now = 10_000
    const inferred = explainMemory({ source: 'shared_understanding' }, now)
    expect(inferred.origin).toBe('inferred')
    expect(inferred.allowsExternalAction).toBe(false)
    const said = explainMemory({ source: 'user_edit', confirmedAt: 1 }, now)
    expect(said.allowsExternalAction).toBe(true)
    const expired = explainMemory({ source: 'user_edit', expiresAt: 5 }, now)
    expect(expired.isExpired).toBe(true)
    expect(expired.allowsExternalAction).toBe(false)
  })
})
