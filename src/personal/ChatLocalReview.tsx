import { useEffect, useRef, useState } from 'react'
import { useLanguage } from '../i18n'
import type { RuntimeBridge } from '../platform/types'
import { NoteForm, ReminderForm, type Persist } from './DayActions'
import { Sheet } from './Sheet'
import { useReminderHealth } from './useReminderHealth'
import type { LocalDraft } from './localDraft'
import { saveLocal, type LocalReceipt } from './localSave'

export function ChatLocalReview({ draft, onClose, saved, notifications, bridge, onBusy }: {
  draft: LocalDraft
  onClose: () => void
  onBusy: (value: boolean) => void
  saved: (receipt: LocalReceipt) => void
  notifications: (permission: boolean) => void
  bridge: RuntimeBridge
}) {
  const en = useLanguage() === 'en'
  const [busy, setBusy] = useState(false)
  useEffect(() => () => onBusy(false), [onBusy])
  const submitting = useRef(false)
  const [error, setError] = useState('')
  const health = useReminderHealth(bridge, draft.panel === 'remind')
  const submit: Persist = async (request, receipt) => {
    if (submitting.current) return
    submitting.current = true
    onBusy(true)
    setBusy(true)
    const result = await saveLocal(bridge, request, receipt, en)
    if (result.ok) {
      saved(result)
      return
    }
    setError(result.text)
    submitting.current = false
    onBusy(false)
    setBusy(false)
  }
  const title = draft.panel === 'todo' ? (en ? 'New to-do' : '添加待办')
    : draft.panel === 'remind' ? (en ? 'Reminder' : '提醒我') : (en ? 'Quick note' : '随手记')
  return <Sheet title={title} onClose={onClose} busy={busy} manageBack={false}>
    {draft.panel === 'remind'
      ? <ReminderForm defaultTitle={draft.title} defaultTime={draft.at} defaultRepeat={draft.repeat}
          busy={busy} status={health} notify={() => notifications(health === 'PERMISSION_DENIED')} submit={submit}/>
      : draft.panel === 'todo'
        ? <ReminderForm defaultTitle={draft.title} defaultRepeat="todo" busy={busy} submit={submit}/>
        : <NoteForm initial={draft.title} busy={busy} submit={submit}/>}
    {error && <p className="tide-note warning" role="alert">{error}</p>}
  </Sheet>
}
