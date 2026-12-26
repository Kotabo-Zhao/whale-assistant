import { useEffect } from 'react'
import type { RuntimeBridge } from '../platform/types'

/** Keep silent delivery limited to the chat the user can actually see. */
export function useChatPresence(bridge: RuntimeBridge, viewing: boolean) {
  useEffect(() => {
    if (!viewing || !bridge.companionDashboard) return
    let heartbeat: number | undefined
    let reported = false
    function report(visible: boolean) {
      reported = visible
      void bridge.companionDashboard({ operation: 'chatPresence', visible }).catch(() => undefined)
    }
    function update() {
      const visible = document.visibilityState === 'visible'
      if (reported === visible) return
      window.clearInterval(heartbeat)
      report(visible)
      // Native presence expires in two minutes if the WebView is lost.
      if (visible) heartbeat = window.setInterval(() => {
        if (document.visibilityState === 'visible') report(true)
        else update()
      }, 60_000)
    }
    document.addEventListener('visibilitychange', update)
    update()
    return () => {
      window.clearInterval(heartbeat)
      document.removeEventListener('visibilitychange', update)
      if (reported) report(false)
    }
  }, [bridge, viewing])
}
