import type { CompanionQuickSettings, RuntimeBridge } from './types'

/** These switches are private to a browser tab, never system permissions. */
export function previewControls(): Pick<RuntimeBridge, 'getCompanionQuickSettings' | 'setCompanionQuickSetting' | 'setCompanionPreset'> {
  const state: CompanionQuickSettings = {
    memoryEnabled: false, bubbleMemoryAccess: false, notificationBubbles: false, candidateNotifications: false,
    notificationCapture: false, knowledgeModelAccess: false, knowledgeModelWrite: false, contextFollowup: false,
    notificationMemorySuggestions: false, automaticNotificationMemory: false, automaticUsageMemory: false,
    automaticAssistantMemory: false, reminders: false, quietHoursEnabled: false, masterPetFullAccess: true,
  }
  const read = () => ({
    ...state,
    masterMemoryAndRag: state.memoryEnabled && state.bubbleMemoryAccess && state.knowledgeModelAccess &&
      state.knowledgeModelWrite && state.automaticAssistantMemory,
    masterProactiveAndNotify: state.notificationCapture && state.notificationBubbles && state.reminders && state.contextFollowup,
  })
  const write = (key: keyof CompanionQuickSettings, value: boolean) => {
    if (key === 'masterMemoryAndRag') {
      state.memoryEnabled = state.bubbleMemoryAccess = state.knowledgeModelAccess = state.knowledgeModelWrite = state.automaticAssistantMemory = value
      if (!value) state.automaticNotificationMemory = state.automaticUsageMemory = state.notificationMemorySuggestions = false
    } else if (key === 'masterProactiveAndNotify') {
      state.notificationCapture = state.notificationBubbles = state.candidateNotifications = state.contextFollowup = state.reminders = value
    } else state[key] = value
    return read()
  }
  return {
    getCompanionQuickSettings: () => Promise.resolve(read()),
    setCompanionQuickSetting: (key, value) => Promise.resolve(write(key, value)),
    setCompanionPreset: preset => {
      write('masterPetFullAccess', preset !== 'strict')
      write('masterMemoryAndRag', preset !== 'strict')
      return Promise.resolve(write('masterProactiveAndNotify', preset === 'fluent'))
    },
  }
}

/** Tab-local design preview, no credentials, native access, background jobs, or device notifications. */
export function dayPreview(): RuntimeBridge['companionDashboard'] {
  type PreviewRow = {id: string; text: string; at: number; hour?: number; minute?: number; weekday?: number}
  const reminders: PreviewRow[] = []
  const notes: PreviewRow[] = []
  let quietStart = 1320, quietEnd = 480
  const island = { floatingIsland: false, nativeNotif: true }
  const item = (row: PreviewRow) => ({ ...row, title: row.text, nextAt: row.at, state: 'scheduled', review: JSON.stringify(row), _review: JSON.stringify(row) })
  const respond = (request: Record<string, unknown>): Record<string, unknown> => {
    const op = typeof request.operation === 'string' ? request.operation : ''
    const text = typeof request.text === 'string' ? request.text.trim() : ''
    const query = typeof request.query === 'string' ? request.query : ''
    if (op === 'liveIslandPrefs') {
      if (typeof request.nativeNotif === 'boolean') island.nativeNotif = request.nativeNotif
      if (typeof request.floatingIsland === 'boolean') island.floatingIsland = request.floatingIsland
      return { ok: true, ...island }
    }
    if (op === 'reminderHealth') return { notificationStatus: 'PREVIEW' }
    if (op === 'quietHoursSet' && typeof request.start === 'number' && typeof request.end === 'number') {
      quietStart = request.start
      quietEnd = request.end
      return { ok: true }
    }
    if (op === 'personalOverview' || op === 'reminderList') {
      const once = reminders.filter(row => row.hour === undefined).map(item)
      const routines = reminders.filter(row => row.hour !== undefined).map(item)
      if (op === 'reminderList') return { items: once, recurring: routines, quietStart, quietEnd, notificationStatus: 'PREVIEW' }
      return { notifications: 'PREVIEW', quietStart, quietEnd, reminders: once, routines, errands: [], tasks: [], updates: [], issues: [] }
    }
    if (op === 'knowledgeAdd' && text) {
      if (notes.some(note => note.text === text)) return { ok: false }
      notes.unshift({ id: crypto.randomUUID(), text, at: Date.now() })
      return { ok: true }
    }
    if (op === 'knowledgeList') return { items: notes.filter(note => note.text.includes(query)).map(note => ({ ...note, source: 'text_file' })) }
    if (['reminderAdd', 'reminderMove', 'recurringAdd', 'recurringEdit', 'recurringDelete', 'reminderDelete'].includes(String(op))) {
      const existing = reminders.findIndex(row => row.id === request.id && JSON.stringify(row) === request.expected)
      if (existing === -1 && !String(op).endsWith('Add')) throw new Error('Entry changed')
      if (String(op).endsWith('Delete')) {
        reminders.splice(existing, 1)
        return { ok: true }
      }
      const row: PreviewRow = { id: existing >= 0 ? reminders[existing].id : crypto.randomUUID(), text, at: Number(request.at) }
      if (String(op).startsWith('recurring')) {
        row.hour = Number(request.hour)
        row.minute = Number(request.minute)
        row.weekday = Number(request.weekday)
        const date = new Date()
        date.setHours(row.hour, row.minute, 0, 0)
        for (let i = 0; i < 8 && (date.getTime() <= Date.now() || (row.weekday && date.getDay() !== row.weekday % 7)); i++) date.setDate(date.getDate() + 1)
        row.at = date.getTime()
      }
      if (!text || !Number.isFinite(row.at) || row.at <= Date.now()) throw new Error('Invalid entry')
      if (existing >= 0) reminders[existing] = row
      else reminders.push(row)
      return { ok: true, id: row.id, review: JSON.stringify(row), notificationStatus: 'PREVIEW' }
    }
    if (['entrustDesk', 'assistantBriefings', 'taskList', 'memoryList'].includes(String(op))) return { items: [] }
    if (op === 'quietOverview') return { metrics: {}, activity: [] }
    if (op === 'guideStatus') return { status: 'unavailable' }
    if (op === 'featureTools') return { items: [], drafts: [], preview: true }
    if (op === 'workerList') return { items: [] }
    if (op === 'chatPresence' || op === 'flushOutbox') return { ok: true }
    throw new Error('浏览器预览不支持助手数据')
  }
  return request => Promise.resolve().then(() => respond(request))
}
