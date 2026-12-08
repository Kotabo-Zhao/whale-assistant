import type { WhaleChatMessage } from './whaleMessageParts'

/** 和安卓 SharedConversationSync 同一套可见记录规则：短时间重复回合并成一条，别的会话不混进来。 */
export const SHARED_DEDUPE_WINDOW_MS = 15_000

export interface SharedChatRow {
  id?: string
  role?: string
  text?: string
  source?: string
  sessionId?: string
  atMs?: number
  seq?: number
}

export function normalizeSharedText(text: string): string {
  return text.trim().replace(/\s+/g, ' ')
}

function sameSharedTurn(
  role: string,
  text: string,
  atMs: number,
  otherRole: string,
  otherText: string,
  otherAtMs: number,
  sameId: boolean,
): boolean {
  if (sameId) return true
  if (role !== otherRole) return false
  if (normalizeSharedText(text) !== normalizeSharedText(otherText)) return false
  if (atMs > 0 && otherAtMs > 0) return Math.abs(atMs - otherAtMs) <= SHARED_DEDUPE_WINDOW_MS
  return atMs <= 0 && otherAtMs <= 0
}

export function syncPetMessages(
  existing: WhaleChatMessage[],
  rows: SharedChatRow[],
  sessionId: string,
  limit: number,
): WhaleChatMessage[] {
  const incoming = rows
    .filter(row => {
      const sid = typeof row.sessionId === 'string' ? row.sessionId : ''
      return (sid === '' || sid === sessionId) && row.source === 'pet' && (row.role === 'user' || row.role === 'assistant') && typeof row.text === 'string' && row.text.trim()
    })
    .map(row => ({
      id: typeof row.id === 'string' && row.id ? row.id : `sync-${row.seq ?? 0}-${row.role}`,
      role: row.role as 'user' | 'assistant',
      text: (row.text || '').trim(),
      atMs: Number(row.atMs ?? 0) || 0,
      seq: Number(row.seq ?? 0) || 0,
    }))
    .sort((a, b) => a.seq - b.seq || a.atMs - b.atMs)

  const next = existing.map(message => ({ ...message }))
  for (const row of incoming) {
    const duplicate = next.some(message => sameSharedTurn(
      message.role,
      message.text,
      Number(message.createdAt ?? 0) || 0,
      row.role,
      row.text,
      row.atMs,
      message.id === row.id,
    ))
    if (duplicate) continue
    const created: WhaleChatMessage = {
      id: row.id,
      role: row.role,
      text: row.text,
      createdAt: row.atMs > 0 ? row.atMs : Date.now(),
    }
    if (row.atMs <= 0) {
      next.push(created)
      continue
    }
    const index = next.findIndex(message => (Number(message.createdAt ?? 0) || 0) > row.atMs)
    if (index < 0) next.push(created)
    else next.splice(index, 0, created)
  }
  return limit > 0 && next.length > limit ? next.slice(-limit) : next
}
