import { useCallback, useEffect, useRef, useState } from 'react'
import { recentArchiveIds } from '../chat/archive'
import type { RuntimeBridge } from '../platform/types'
import { parseDayBook, recentSessions, type DayBook } from './daybook'

export function useDayBook(bridge: RuntimeBridge) {
  const [book, setBook] = useState<DayBook | null>(null)
  const [failure, setFailure] = useState(false)
  const [now, setNow] = useState(Date.now)
  const [sessions, setSessions] = useState<{ id: string }[]>(recentSessions)
  const generation = useRef(0)
  const invalidate = useCallback(() => { generation.current++ }, [])
  const refresh = useCallback(async () => {
    if (document.hidden) return
    const current = ++generation.current
    setNow(Date.now())
    const ids = await recentArchiveIds().catch(() => undefined)
    if (generation.current !== current) return
    const recent = ids?.map(id => ({ id })) ?? recentSessions()
    setSessions(recent)
    try {
      const data = await bridge.companionDashboard({ operation: 'personalOverview', sessions: recent.map(s => s.id) })
      if (generation.current !== current) return
      const value = parseDayBook(data)
      if (value.issues.length >= 5) throw new Error()
      setBook(value)
      setFailure(false)
    } catch {
      if (generation.current === current) setFailure(true)
    }
  }, [bridge])
  const running = book?.entries.some(item => item.state === 'running')
  useEffect(() => {
    let timer: number
    let alive = true
    const wake = () => {
      window.clearTimeout(timer)
      if (!alive) return
      if (document.hidden) { invalidate(); return }
      void refresh().finally(() => {
        if (alive && !document.hidden) {
          window.clearTimeout(timer)
          timer = window.setTimeout(wake, running ? 12000 : 60500 - Date.now() % 60000)
        }
      })
    }
    wake()
    const events = ['focus', 'whale:ui-refresh', 'whale:assistant-push', 'storage']
    for (const event of events) window.addEventListener(event, wake)
    document.addEventListener('visibilitychange', wake)
    return () => {
      alive = false
      window.clearTimeout(timer)
      invalidate()
      for (const event of events) window.removeEventListener(event, wake)
      document.removeEventListener('visibilitychange', wake)
    }
  }, [refresh, running, invalidate])
  return { book, sessions, refresh, now, failure }
}
