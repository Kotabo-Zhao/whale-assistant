import { useEffect, useState } from 'react'
import type { RuntimeBridge } from '../platform/types'

/** A status check never requests notification permission or delays a local write. */
export function useReminderHealth(bridge: RuntimeBridge, enabled: boolean, initial = '') {
  const [health, setHealth] = useState(initial)
  useEffect(() => {
    setHealth(initial)
    if (!enabled || !bridge.companionDashboard) return
    let revision = 0
    function check() {
      const ticket = ++revision
      if (document.hidden) return
      void Promise.resolve(bridge.companionDashboard({ operation: 'reminderHealth' })).then(result => {
        if (revision === ticket) setHealth(typeof result.notificationStatus === 'string' ? result.notificationStatus : 'UNAVAILABLE')
      }).catch(() => { if (revision === ticket) setHealth('UNAVAILABLE') })
    }
    // A successful save includes the status at the time of the write.
    if (!initial) check()
    window.addEventListener('focus', check)
    window.addEventListener('whale:notifications-changed', check)
    document.addEventListener('visibilitychange', check)
    return () => {
      revision++
      window.removeEventListener('focus', check)
      window.removeEventListener('whale:notifications-changed', check)
      document.removeEventListener('visibilitychange', check)
    }
  }, [bridge, enabled, initial])
  return health
}
