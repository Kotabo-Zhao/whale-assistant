import { useEffect, useRef, useState } from 'react'
import { useLanguage } from '../i18n'
import type { RuntimeBridge } from '../platform/types'
import { NoteForm, ReminderForm, type Persist } from './DayActions'
import { Sheet } from './Sheet'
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
  const [health, setHealth] = useState('')
  useEffect(() => {
    if (draft.panel !== 'remind') return
    let current = 0
    function check() {
      const request = ++current
      if (document.hidden) return
      void bridge.companionDashboard({ operation: 'reminderHealth' }).then(result => {
        if (current === request && typeof result.notificationStatus === 'string') setHealth(result.notificationStatus)
      }).catch(() => { if (current === request) setHealth('UNKNOWN') })
    }
    check()
    window.addEventListener('focus', check)
    document.addEventListener('visibilitychange', check)
    return () => {
      current++
      window.removeEventListener('focus', check)
      document.removeEventListener('visibilitychange', check)
    }
  }, [bridge, draft.panel])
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
  const title = draft.panel === 'remind' ? (en ? 'Reminder' : '提醒我') : (en ? 'Quick note' : '随手记')
  return <Sheet title={title} onClose={onClose} busy={busy} manageBack={false}>
    {draft.panel === 'remind'
      ? <ReminderForm defaultTitle={draft.title} defaultTime={draft.at} defaultRepeat={draft.repeat}
          busy={busy} status={health} notify={() => notifications(health === 'PERMISSION_DENIED')} submit={submit}/>
      : <NoteForm initial={draft.title} busy={busy} submit={submit}/>}
    {error && <p className="tide-note warning" role="alert">{error}</p>}
  </Sheet>
}
