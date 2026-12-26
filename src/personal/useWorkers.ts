import { useCallback, useEffect, useRef, useState } from 'react'
import type { RuntimeBridge } from '../platform/types'
import { useVisiblePoll } from '../chat/useVisiblePoll'
import { invalidateDayBook } from './useDayBook'
import { workerHighlights, workerList, type Worker } from './workers'

/** Keep the list fresh without polling a hidden chat or replacing a newer explicit refresh. */
export function useWorkers(bridge: RuntimeBridge, visible = true) {
  const [items, setItems] = useState<Worker[]>()
  const [selected, open] = useState<Worker | null>(null)
  const [failed, setFailed] = useState(false)
  const version = useRef(0)
  const signature = useRef('')
  const drafts = useRef(new Map<string, string>())
  const read = useCallback(async () => {
    if (!visible || document.hidden || !bridge.companionDashboard) return
    const ticket = ++version.current
    try {
      const result = await bridge.companionDashboard({ operation: 'workerList' })
      if (version.current !== ticket) return
      const rows = workerList(result)
      const key = JSON.stringify([rows, workerHighlights(rows).map(row => row.id)])
      setFailed(false)
      if (signature.current !== key) {
        signature.current = key
        setItems(rows)
      }
    } catch {
      if (version.current === ticket) setFailed(true)
    }
  }, [bridge, visible])
  useVisiblePoll(visible, 6000, read)
  const changed = useCallback(() => {
    invalidateDayBook(bridge)
    void read()
  }, [read, bridge])
  useEffect(() => {
    if (!visible) {
      version.current++
      open(null)
    }
  }, [visible])
  return { items, failed, read, changed, open, selected, drafts }
}
