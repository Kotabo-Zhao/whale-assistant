import { Capacitor } from '@capacitor/core'
import type { RuntimeBridge } from '../platform/types'

export type UndoReminder = { operation: 'reminderDelete' | 'recurringDelete'; id: string; expected: string }
type UndoTodo = { operation: 'taskDelete'; id: string; expectedState: 'open'; expectedRevision: string }
export type LocalReceipt = { ok: boolean; text: string; undo?: UndoReminder | UndoTodo; notificationStatus?: string }

/** Keep writes single-shot. A lost reply can mean that the first attempt succeeded. */
export async function saveLocal(bridge: RuntimeBridge, request: Record<string, unknown>, receipt: string, en: boolean): Promise<LocalReceipt> {
  try {
    const result = await bridge.companionDashboard(request)
    if (request.operation === 'knowledgeAdd' && result.ok === false) {
      return { ok: false, text: en ? 'Already in your library.' : '这段文字已经在资料库里了。' }
    }
    if (request.operation === 'taskAdd') {
      if (result.code === 'TASK_EXISTS') return { ok: false, text: en ? 'Already on your to-do list.' : '待办里已经有这一项了。' }
      if (result.code === 'SENSITIVE_TITLE') return { ok: false, text: en ? 'Remove sensitive details first.' : '请先移除标题中可能敏感的内容。' }
      if (result.code === 'INVALID_TITLE') return { ok: false, text: en ? 'Use a single line up to 140 characters.' : '请用 140 字以内的一行文字。' }
    }
    if (result.ok !== true) throw new Error()
    const created = request.operation === 'reminderAdd' || request.operation === 'recurringAdd'
    const undo: LocalReceipt['undo'] = request.operation === 'taskAdd' && typeof result.id === 'string' &&
      result.id && typeof result.revision === 'string' && result.revision ? {
        operation: 'taskDelete', id: result.id, expectedState: 'open', expectedRevision: result.revision,
      } : created && typeof result.id === 'string' && result.id &&
      typeof result.review === 'string' && result.review ? {
        operation: request.operation === 'reminderAdd' ? 'reminderDelete' : 'recurringDelete',
        id: result.id, expected: result.review,
      } : undefined
    return {
      ok: true,
      text: Capacitor.isNativePlatform() ? receipt : (en ? 'Saved in this preview until reload.' : '仅在这次预览中保存，刷新页面即清除。'),
      ...(created ? { notificationStatus: typeof result.notificationStatus === 'string' ? result.notificationStatus : 'UNAVAILABLE' } : {}),
      ...(undo && { undo }),
    }
  } catch {
    return { ok: false, text: en ? 'Check the latest entry before trying again.' : '没能确认保存结果，请先核对最新记录。' }
  }
}
