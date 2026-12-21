import { useCallback, useRef, useState } from 'react'
import { Bell, BellRing, ChevronRight, MoonStar } from 'lucide-react'
import { useLanguage } from '../i18n'
import { CompanionSettingsButton } from '../components/CompanionSettingsButton'
import { QuietDayCard, type QuietOverview } from '../components/QuietDayCard'
import type { RuntimeBridge } from '../platform/types'
import { PageHeader } from './PageHeader'
import { QuietHours } from './QuietHours'
import { Sheet } from './Sheet'
import { timeOfDay } from './daybook'
import { saveLocal } from './localSave'
import { useDayBook } from './useDayBook'
import type { Persist } from './DayActions'

/** Preferences only. Reminders themselves are owned by Plan. */
export function NotificationPage({ back, bridge, notifications }: {
  back: () => void; bridge: RuntimeBridge; notifications: (request: boolean) => void
}) {
  const en = useLanguage() === 'en'
  const title = en ? 'Notifications and quiet hours' : '通知与免打扰'
  const quiet = en ? 'Quiet hours' : '免打扰时段'
  const { book, refresh, failure } = useDayBook(bridge)
  const [editing, setEditing] = useState(false)
  const [saving, setSaving] = useState(false)
  const [showReport, setShowReport] = useState(false)
  const [error, setError] = useState('')
  const [receipt, setReceipt] = useState('')
  const busy = useRef(false)
  const loadReport = useCallback(async (): Promise<QuietOverview> => {
    const { metrics, activity } = await bridge.companionDashboard({ operation: 'quietOverview' })
    return {
      metrics: metrics && typeof metrics === 'object' ? metrics as QuietOverview['metrics'] : {},
      activity: Array.isArray(activity) ? activity as NonNullable<QuietOverview['activity']> : [],
    }
  }, [bridge])
  const persist: Persist = async (request, message) => {
    if (busy.current) return
    busy.current = true
    setSaving(true)
    try {
      const result = await saveLocal(bridge, request, message, en)
      if (result.ok) {
        await refresh()
        setEditing(false)
        setReceipt(result.text)
      } else setError(result.text)
    } finally {
      setSaving(false)
      busy.current = false
    }
  }
  const start = book?.quietStart
  const end = book?.quietEnd
  return <section className="tide-home tide-preferences" aria-label={title}>
    <PageHeader title={title} back={back}/>
    <div className="tide-list">
      {start != null && end != null && <button className="tide-row" type="button"
        onClick={() => { setReceipt(''); setError(''); setEditing(true) }}>
        <MoonStar size={19}/><span className="tide-item">{quiet}</span>
        <small>{timeOfDay(start)} – {timeOfDay(end)}</small><ChevronRight size={17}/>
      </button>}
      {failure && <button className="tide-row" type="button" onClick={() => void refresh()}>
        {en ? 'Reload quiet hours' : '重新读取免打扰时段'}
      </button>}
      <button className="tide-row" type="button" onClick={() => notifications(book?.notifications === 'PERMISSION_DENIED')}>
        <BellRing size={19}/><span className="tide-item">{en ? 'System notifications' : '系统通知权限'}</span>
        {book && book.notifications !== 'PREVIEW' && <small>{book.notifications === 'READY' ?
          (en ? 'Allowed' : '已开启') : (en ? 'Check' : '去检查')}</small>}
        <ChevronRight size={17}/>
      </button>
    </div>
    {receipt && <p role="status" className="tide-small">{receipt}</p>}
    <CompanionSettingsButton section="quiet" disabled={saving}/>
    <details className="tide-quiet" onToggle={event => setShowReport(event.currentTarget.open)}>
      <summary><Bell size={18}/>{en ? 'Weekly interruptions' : '本周打扰统计'}<ChevronRight size={18}/></summary>
      {showReport && <QuietDayCard load={loadReport}/>}
    </details>
    {editing && start != null && end != null && <Sheet title={quiet} busy={saving} onClose={() => setEditing(false)}>
      <QuietHours start={start} end={end} busy={saving} submit={persist}/>
      {error && <p className="tide-note warning" role="alert">{error}</p>}
    </Sheet>}
  </section>
}
