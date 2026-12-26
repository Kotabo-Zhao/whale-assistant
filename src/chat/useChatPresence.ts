import { useEffect } from 'react'
import type { RuntimeBridge } from '../platform/types'

/** Keep silent delivery limited to the chat the user can actually see. */
export function useChatPresence(bridge: RuntimeBridge, viewing: boolean) {
  useEffect(() => {
    if (!viewing || !bridge.companionDashboard) return
    let heartbeat: number | undefined
    let reported = false
    async function report(visible: boolean) {
      reported = visible
      try {
        await bridge.companionDashboard({ operation: 'chatPresence', visible })
      } catch {
        // The WebView can already be detached on teardown. Native presence expires on its own.
      }
    }
    function update() {
      const visible = document.visibilityState === 'visible'
      if (reported === visible) return
      window.clearInterval(heartbeat)
      void report(visible)
      // Native presence expires in two minutes if the WebView is lost.
      if (visible) heartbeat = window.setInterval(() => {
        if (document.visibilityState === 'visible') void report(true)
        else update()
      }, 60_000)
    }
    document.addEventListener('visibilitychange', update)
    update()
    return () => {
      window.clearInterval(heartbeat)
      document.removeEventListener('visibilitychange', update)
      if (reported) void report(false)
    }
  }, [bridge, viewing])
}
