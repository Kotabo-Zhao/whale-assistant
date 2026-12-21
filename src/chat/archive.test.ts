import { describe, expect, it, vi } from 'vitest'
import { alternate, Archive, buildIndex, recovered, selectAnswer } from './archive'
import type { WhaleChatMessage } from './whaleMessageParts'

describe('conversation recovery', () => {
  it('preserves all chats and keeps the home task lookup recent and free of trashed messages', () => {
    const sessions = Array.from({ length: 27 }, (_, i) => ({
      id: 's' + i, title: 'chat', messages: [], updatedAt: i, trashed: i === 26,
    }))
    const index = buildIndex(sessions, 's8')
    expect(index.ids).toEqual(sessions.map(row => row.id))
    expect(index.activeSessionId).toBe('s8')
    expect(index.recent).toHaveLength(24)
    expect(index.recent?.[0]).toBe('s25')
    expect(index.recent).not.toContain('s26')
  })

  it('never replays a task with uncertain delivery', () => {
    const rows = (['queued','sending','cancelled','failed'] as const).map((delivery, i) =>
      ({id: String(i), role: 'user' as const, text: 'message', delivery}))
    const { messages } = recovered({id:'one',title:'chat',updatedAt:1,messages:rows})
    expect(messages.map(m => m.delivery)).toEqual(['unknown','unknown','cancelled','failed'])
    expect(messages[0].local).toBe(true)
    expect(rows[0].delivery).toBe('queued')
  })
  it('cycles versions without nested snapshots or dropping earlier alternatives', () => {
    const answer = (id: string): WhaleChatMessage => ({ role:'assistant', id, text:id })
    const second = alternate(answer('a'),answer('b'))
    const third = alternate(selectAnswer(second,-1),answer('c'))
    expect(third.variants?.map(m=>m.id)).toEqual(['a','b','c'])
    expect(third.variants?.every(m=>!m.variants)).toBe(true)
    expect(selectAnswer(third,1).id).toBe('a')
    expect(selectAnswer(third,-1).id).toBe('b')
  })
})

it('does not rewrite a restored chat and only persists the changed draft', async () => {
  const row = { id: 'one', title: 'hi', updatedAt: 10, messages: [] }
  const draft = { text: 'first', images: [], files: [] }
  const fixture = { activeSessionId: 'one', sessions: [row], drafts: { one: draft } }
  const store = { put: vi.fn(), delete: vi.fn() }
  const transaction = vi.fn(() => {
    const tx = { objectStore: () => store, oncomplete: () => {} }
    queueMicrotask(() => tx.oncomplete())
    return tx
  })
  const db = new Archive({ transaction } as unknown as IDBDatabase, fixture)
  await db.save({ ...fixture, drafts: { one: draft } })
  expect(transaction).not.toHaveBeenCalled()
  const next = { ...draft, text: 'changed' }
  const changed = { ...fixture, drafts: { one: next } }
  await Promise.all([db.save(changed), db.save(changed)])
  expect(transaction).toHaveBeenCalledOnce()
  expect(store.put).toHaveBeenCalledTimes(1)
  expect(store.put).toHaveBeenCalledWith(next, 'd:one')
  expect(store.delete).not.toHaveBeenCalled()
  expect(recovered(row)).toBe(row)
})
