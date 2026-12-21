import { useLayoutEffect, useRef } from 'react'
import { Capacitor } from '@capacitor/core'
import { runtimeBridge } from './platform/native'

/** Keep the single App navigation visible around the isolated conversation WebView. */
export function useHarnessViewport(view: string, covered: boolean): void {
  const hiddenPublished = useRef(false)
  useLayoutEffect(() => {
    if (!Capacitor.isNativePlatform() || !runtimeBridge.setHarnessViewport) return
    // The native surface has only two modes. Other app pages do not move it.
    const visible = view === 'harness' && !covered
    if (!visible && hiddenPublished.current) return
    const host = document.querySelector<HTMLElement>('.app-main:not([hidden])')
    if (!host) return
    let frame = 0, second = 0, closed = false
    const publish = () => {
      cancelAnimationFrame(frame); cancelAnimationFrame(second)
      frame = requestAnimationFrame(() => {
        second = requestAnimationFrame(() => {
          if (closed || (!visible && hiddenPublished.current)) return
          hiddenPublished.current = !visible
          const box = host.getBoundingClientRect()
          void runtimeBridge.setHarnessViewport?.({ view, visible,
            x: box.x, y: box.y, width: box.width, height: box.height, viewportWidth: window.innerWidth }).catch(() => { if (!closed) hiddenPublished.current = false })
        })
      })
    }
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(publish)
    observer?.observe(host)
    window.addEventListener('resize',publish)
    window.visualViewport?.addEventListener('resize',publish)
    publish()
    return () => {
      closed = true; cancelAnimationFrame(frame); cancelAnimationFrame(second)
      observer?.disconnect(); window.removeEventListener('resize',publish)
      window.visualViewport?.removeEventListener('resize',publish)
    }
  }, [view,covered])
}
