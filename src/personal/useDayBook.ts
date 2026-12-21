import { useCallback, useEffect, useRef, useState } from 'react'
import { recentArchiveIds } from '../chat/archive'
import type { RuntimeBridge } from '../platform/types'
import { parseDayBook, recentSessions, type DayBook } from './daybook'

type Snapshot = { book: DayBook; sessions: { id: string }[]; at: number }
type Source = { data?: Snapshot; pending?: Promise<Snapshot>; revision: number }

// Today and Plan present the same snapshot. Collapse duplicate mounts, focus and visibility events.
const sources = new WeakMap<RuntimeBridge, Source>()
function sourceFor(bridge: RuntimeBridge) {
  let value = sources.get(bridge)
  if (!value) {
    value = { revision: 0 }
    sources.set(bridge, value)
  }
  return value
}

export function invalidateDayBook(bridge: RuntimeBridge) {
  const source = sources.get(bridge)
  if (source) {
    source.revision++
    source.data = undefined
    source.pending = undefined
  }
}

async function load(bridge: RuntimeBridge): Promise<Snapshot> {
  const ids = await recentArchiveIds().catch(() => undefined)
  const sessions = ids?.map(id => ({ id })) ?? recentSessions()
  const reply = await bridge.companionDashboard({ operation: 'personalOverview', sessions: sessions.map(s => s.id) })
  const book = parseDayBook(reply)
  if (book.issues.length >= 5) throw new Error('Overview unavailable')
  return { book, sessions, at: Date.now() }
}

export function readDayBook(bridge: RuntimeBridge) {
  const source = sourceFor(bridge)
  if (source.pending) return source.pending
  if (source.data && Date.now() - source.data.at < 8000) return Promise.resolve(source.data)
  const revision = source.revision
  source.pending = load(bridge).then(snapshot => {
    if (source.revision === revision) source.data = snapshot
    return snapshot
  }).finally(() => {
    if (source.revision === revision) source.pending = undefined
  })
  return source.pending
}

export function useDayBook(bridge: RuntimeBridge) {
  const [snapshot, setSnapshot] = useState(() => sourceFor(bridge).data)
  const [failure, setFailure] = useState(false)
  const [now, setNow] = useState(Date.now)
  const generation = useRef(0)
  const cancelRead = useCallback(() => { generation.current++ }, [])
  const read = useCallback(async () => {
    if (document.hidden) return
    const current = ++generation.current
    const revision = sourceFor(bridge).revision
    setNow(Date.now())
    try {
      const value = await readDayBook(bridge)
      if (generation.current !== current || sourceFor(bridge).revision !== revision) return
      setSnapshot(value)
      setFailure(false)
    } catch {
      if (generation.current === current && sourceFor(bridge).revision === revision) setFailure(true)
    }
  }, [bridge])
  const refresh = useCallback(() => {
    invalidateDayBook(bridge)
    return read()
  }, [bridge, read])
  const running = !!snapshot?.book.entries.some(item => item.state === 'running')
  useEffect(() => {
    let timer: number
    let alive = true
    const wake = (event?: Event) => {
      window.clearTimeout(timer)
      if (!alive) return
      if (document.hidden) {
        cancelRead()
        invalidateDayBook(bridge)
        return
      }
      if (event && !['focus', 'visibilitychange'].includes(event.type)) invalidateDayBook(bridge)
      void read().finally(() => {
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
      cancelRead()
      for (const event of events) window.removeEventListener(event, wake)
      document.removeEventListener('visibilitychange', wake)
    }
  }, [bridge, cancelRead, read, running])
  return { book: snapshot?.book ?? null, sessions: snapshot?.sessions ?? [], refresh, now, failure }
}
