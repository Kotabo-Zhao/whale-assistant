import { useCallback, useEffect, useRef, useState } from 'react'
import { companionRows, type CompanionRow } from '../platform/companion'
import type { RuntimeBridge } from '../platform/types'
import { invalidateDayBook } from './useDayBook'

export type TodoState = 'open' | 'candidate' | 'done' | 'cancelled'
export type Todo = CompanionRow & { state: TodoState; revision: string }
export type TodoFilter = 'all' | TodoState

export const filters: TodoFilter[] = ['all', 'open', 'candidate', 'done', 'cancelled']
export function todoLabel(key: TodoFilter, en: boolean) {
  return (en ? {
    all: 'All', open: 'To do', candidate: 'Review', done: 'Done', cancelled: 'Cancelled',
  } : {
    all: '全部', open: '待处理', candidate: '待核实', done: '已完成', cancelled: '已取消',
  })[key]
}

export function activeTime(row: Todo) {
  return row.state === 'open' && row.reminderStatus === 1 && typeof row.reminderAtMs === 'number' ? row.reminderAtMs : 0
}

export function todoSource(row: CompanionRow) {
  return typeof row.sourceRecordId === 'string' && /^[a-f0-9-]{36}$/i.test(row.sourceRecordId) &&
    typeof row.sourceRevision === 'string' && /^[a-f0-9]{64}$/i.test(row.sourceRevision)
    ? { id: row.sourceRecordId, revision: row.sourceRevision } : null
}

function rows(raw: unknown) {
  return companionRows(raw).map((row): Todo => {
    if (!row.id || !['open', 'candidate', 'done', 'cancelled'].includes(row.state ?? '') ||
      typeof row.revision !== 'string' || !/^[a-f0-9]{64}$/i.test(row.revision)) throw new Error('Invalid to-do')
    return { ...row, state: row.state as TodoState, revision: row.revision }
  })
}

/** Filter on the device before paging. A slow result for an old query can't replace a newer one. */
export function useTodos(bridge: RuntimeBridge) {
  const [items, setItems] = useState<Todo[]>([])
  const [filter, setFilter] = useState<TodoFilter>('all')
  const [query, setQuery] = useState('')
  const [nextOffset, setNext] = useState<number | null>(null)
  const [revision, reload] = useState(0)
  const [loading, setLoading] = useState(true)
  const [failed, fail] = useState(false)
  const ticket = useRef(0)
  const load = useCallback(async (offset: number, append = false) => {
    const job = ++ticket.current
    setLoading(true)
    fail(false)
    try {
      const page = await bridge.companionDashboard({ operation: 'taskList', state: filter, query: query.trim(), offset })
      if (job !== ticket.current) return
      const chunk = rows(page.items)
      setItems(current => {
        if (!append) return chunk
        const shown = new Set(current.map(item => item.id))
        return [...current, ...chunk.filter(item => !shown.has(item.id))]
      })
      const next = page.nextOffset
      setNext(typeof next === 'number' && Number.isSafeInteger(next) && next > offset ? next : null)
    } catch {
      if (job === ticket.current) fail(true)
    } finally {
      if (job === ticket.current) setLoading(false)
    }
  }, [bridge, filter, query])

  useEffect(() => {
    const request = ticket
    setLoading(true)
    setItems([])
    setNext(null)
    fail(false)
    const timer = query.trim() ? window.setTimeout(() => void load(0), 160) : undefined
    if (timer === undefined) void load(0)
    return () => {
      request.current++
      window.clearTimeout(timer)
    }
  }, [load, query, revision])

  const refresh = () => reload(value => value + 1)
  const added = () => {
    invalidateDayBook(bridge)
    setFilter('all')
    setQuery('')
    refresh()
  }

  // Reconcile only the version we updated. Subsequent user actions must carry the new revision.
  const changed = (row: Todo, response: Record<string, unknown>, state?: TodoState, at?: number) => {
    invalidateDayBook(bridge)
    if (state && (typeof response.revision !== 'string' || !/^[a-f0-9]{64}$/i.test(response.revision))) {
      refresh()
      return
    }
    const remove = !state || (filter !== 'all' && state !== filter)
    // Active rows come first in storage. A completed row stays visible for undo, but
    // may have moved beyond the next page. Overlap by one and deduplicate by ID.
    const movedDown = (row.state === 'candidate' || row.state === 'open') && (state === 'done' || state === 'cancelled')
    if (remove || movedDown) setNext(value => value === null ? null : Math.max(0, value - 1))
    setItems(current => current.flatMap(item => {
      if (item.id !== row.id || item.revision !== row.revision) return [item]
      if (remove || !state) return []
      return [{
        ...item, state, revision: response.revision as string,
        reminderAtMs: at, reminderStatus: at ? 1 : 0,
      }]
    }))
  }

  return {
    items, loading, failed, refresh, filter, setFilter, query, setQuery, added, changed,
    more: nextOffset === null ? undefined : () => { if (!loading) void load(nextOffset, true) },
  }
}
