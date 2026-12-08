import { describe, expect, it } from 'vitest'
import { syncPetMessages } from './sharedConversation'
import type { WhaleChatMessage } from './whaleMessageParts'

function msg(id: string, role: 'user' | 'assistant', text: string, createdAt: number): WhaleChatMessage {
  return { id, role, text, createdAt }
}

describe('syncPetMessages', () => {
  it('inserts pet turns by time and leaves app messages in place', () => {
    const existing = [
      msg('u-app', 'user', 'App 里先问的', 1_000),
      msg('a-app', 'assistant', 'App 里先答的', 1_100),
    ]
    const merged = syncPetMessages(existing, [
      { id: 'sync-1-u', role: 'user', text: '桌宠后问', source: 'pet', sessionId: 's-1', atMs: 2_000, seq: 1 },
      { id: 'sync-2-a', role: 'assistant', text: '桌宠后答', source: 'pet', sessionId: 's-1', atMs: 2_100, seq: 2 },
      { id: 'sync-3-u', role: 'user', text: '这是 App 账本里的', source: 'app', sessionId: 's-1', atMs: 3_000, seq: 3 },
      { id: 'sync-4-u', role: 'user', text: '别的会话', source: 'pet', sessionId: 's-2', atMs: 500, seq: 4 },
    ], 's-1', 40)
    expect(merged.map(item => item.text)).toEqual(['App 里先问的', 'App 里先答的', '桌宠后问', '桌宠后答'])
  })

  it('drops a pet row that repeats the same turn inside the dedupe window', () => {
    const existing = [msg('u1', 'user', '你好', 5_000)]
    const merged = syncPetMessages(existing, [
      { id: 'sync-1-u', role: 'user', text: '你好', source: 'pet', sessionId: 's-1', atMs: 5_400, seq: 1 },
      { id: 'sync-2-u', role: 'user', text: '你好', source: 'pet', sessionId: 's-1', atMs: 30_000, seq: 2 },
    ], 's-1', 40)
    expect(merged.map(item => item.id)).toEqual(['u1', 'sync-2-u'])
  })

  it('does not let a missing timestamp jump ahead of newer messages', () => {
    const existing = [msg('u1', 'user', '新的', 9_000)]
    const merged = syncPetMessages(existing, [
      { id: 'sync-old', role: 'assistant', text: '没有时间的旧回复', source: 'pet', sessionId: '', atMs: 0, seq: 1 },
    ], 's-1', 40)
    expect(merged.map(item => item.text)).toEqual(['新的', '没有时间的旧回复'])
  })

  it('keeps the newest rows when the session is full', () => {
    const existing = [msg('old', 'user', '很久以前', 100)]
    const rows = Array.from({ length: 5 }, (_, index) => ({
      id: `sync-${index}`,
      role: 'assistant' as const,
      text: `第${index}条`,
      source: 'pet',
      sessionId: 's-1',
      atMs: 1_000 + index,
      seq: index + 1,
    }))
    const merged = syncPetMessages(existing, rows, 's-1', 3)
    expect(merged.map(item => item.text)).toEqual(['第2条', '第3条', '第4条'])
  })
})