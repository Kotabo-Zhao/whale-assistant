import { useEffect, useRef } from 'react'

/** Resume a background read without restarting its timer on every keystroke. */
export function useVisiblePoll(visible: boolean, interval: number, read: () => Promise<void>) {
  const latest = useRef(read)
  const started = useRef(-Infinity)
  const pending = useRef(false)
  useEffect(() => { latest.current = read }, [read])

  useEffect(() => {
    if (!visible) return
    let stopped = false
    let timer: number | undefined
    function schedule(delay: number) {
      window.clearTimeout(timer)
      if (stopped || document.hidden) return
      if (delay > 0) timer = window.setTimeout(() => { void refresh() }, delay)
      else void refresh()
    }
    async function refresh() {
      if (stopped || document.hidden) return
      if (pending.current) {
        schedule(interval)
        return
      }
      pending.current = true
      started.current = performance.now()
      try {
        await latest.current()
      } finally {
        pending.current = false
        if (!stopped) schedule(interval)
      }
    }
    function resume() {
      // Tab taps, foreground and focus notifications often arrive together.
      schedule(Math.min(interval, 1500) - (performance.now() - started.current))
    }
    resume()
    window.addEventListener('focus', resume)
    document.addEventListener('visibilitychange', resume)
    return () => {
      stopped = true
      window.clearTimeout(timer)
      window.removeEventListener('focus', resume)
      document.removeEventListener('visibilitychange', resume)
    }
  }, [visible, interval])
}
