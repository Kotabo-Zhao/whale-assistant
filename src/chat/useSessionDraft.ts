import { useCallback, useEffect, useState, type SetStateAction } from 'react'

// Each async upload keeps the setter for the session where it started.
// Keep drafts in memory only and discard them when a session is removed.
export function useSessionDraft<T>(sessions: { id: string }[], id: string, empty: T) {
  const [drafts, setDrafts] = useState(() => new Map<string, T>())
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
    const removed = [...drafts.keys()].filter(key => !sessions.some(session => session.id === key))
    if (removed.length) setDrafts(prev => {
      const next = new Map(prev)
      removed.forEach(key => next.delete(key))
      return next
    })
  }, [sessions, drafts])
  return [drafts.get(id) ?? empty, update, drafts] as const
}
