import { useCallback, useEffect, useState, type SetStateAction } from 'react'

// Each async upload keeps the setter for the session where it started.
// Hydrate once, then let the archive persist changes alongside the corresponding sessions.
export function useSessionDraft<T>(sessions: { id: string }[], id: string, empty: T, initial?: Record<string, T>) {
  const [drafts, setDrafts] = useState(() => new Map<string, T>(Object.entries(initial ?? {})))
  const update = useCallback((action: SetStateAction<T>) => {
    setDrafts(prev => {
      const next = new Map(prev)
      const value = typeof action === 'function'
        ? (action as (previous: T) => T)(prev.get(id) ?? empty)
        : action
      next.set(id, value)
      return next
    })
  }, [id, empty])
  useEffect(() => {
    const live = new Set(sessions.map(session => session.id))
    const removed = [...drafts.keys()].filter(key => !live.has(key))
    if (removed.length) setDrafts(prev => {
      const next = new Map(prev)
      removed.forEach(key => next.delete(key))
      return next
    })
  }, [sessions, drafts])
  return [drafts.get(id) ?? empty, update, drafts] as const
}
