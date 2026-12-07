export type MemoryOrigin = 'user_said' | 'inferred' | 'captured'

export interface MemoryView {
  origin: MemoryOrigin
  confidence: 'confirmed' | 'unverified'
  evidence: string
  why: string
  expiresAt: number
  isExpired: boolean
  allowsExternalAction: boolean
}

/** 和 Android 侧 MemoryProvenance 同一套规则，方便界面和测试不依赖真机。 */
export function explainMemory(row: Record<string, unknown>, nowMs: number): MemoryView {
  const source = typeof row.source === 'string' ? row.source : ''
  const origin: MemoryOrigin = source === 'user_edit' || source === 'user_notification' || source === 'assistant_tool' || source === 'user_understanding'
    ? 'user_said'
    : source === 'auto_notification' || source === 'auto_usage' || source === 'auto_notification_group'
      ? 'captured'
      : source === 'auto_understanding' || source === 'shared_understanding'
        ? 'inferred'
        : 'inferred'
  const confirmedAt = typeof row.confirmedAt === 'number' ? row.confirmedAt : 0
  const pending = row.status === 'pending'
  const confidence = pending || (origin === 'inferred' && confirmedAt <= 0) ? 'unverified' : 'confirmed'
  const evidence = typeof row.evidenceSource === 'string' && row.evidenceSource
    ? row.evidenceSource
    : typeof row.sourceRecordId === 'string' ? row.sourceRecordId : ''
  const why = origin === 'user_said'
    ? '因为你说过或改过这条'
    : origin === 'captured'
      ? '自动收藏或通知整理时留下的'
      : '这是从对话或资料里推断的，还没当事实用'
  const expiresAt = typeof row.expiresAt === 'number' ? row.expiresAt : typeof row.validUntil === 'number' ? row.validUntil : 0
  const isExpired = expiresAt > 0 && expiresAt <= nowMs
  return {
    origin,
    confidence,
    evidence,
    why,
    expiresAt,
    isExpired,
    allowsExternalAction: origin === 'user_said' && confidence === 'confirmed' && !isExpired,
  }
}
