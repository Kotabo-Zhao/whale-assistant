import { BellOff, ChevronRight } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { RuntimeBridge } from '../platform/types'
import { useReminderHealth } from './useReminderHealth'

export function ReminderAccess({ bridge, initial, notify }: {
  bridge: RuntimeBridge
  initial?: string
  notify: (permission: boolean) => void
}) {
  const en = useLanguage() === 'en'
  const status = useReminderHealth(bridge, true, initial)
  if (!status || status === 'READY' || status === 'PREVIEW') return null
  const permission = status === 'PERMISSION_DENIED'
  const unknown = status === 'UNAVAILABLE'
  const note = unknown ? (en ? 'Check notification access' : '请检查通知权限') :
    status === 'CHANNEL_DISABLED' ? (en ? 'Reminder alerts are off' : '提醒通知已关闭') :
      (en ? 'Notifications are off' : '通知未开启，仅保存到安排')
  return <button type="button" className="local-access" onClick={() => notify(permission)}>
    <BellOff size={15} aria-hidden="true"/>
    <span>{note}</span>
    <strong>{permission ? (en ? 'Enable' : '开启通知') : (en ? 'Settings' : '去设置')}</strong>
    <ChevronRight size={15} aria-hidden="true"/>
  </button>
}
