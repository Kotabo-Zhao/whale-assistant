import type { WhaleSource } from '../platform/types'

const kinds = new Set(['reminders', 'routines', 'knowledge', 'memory', 'tasks'])

/** Never accept a title, excerpt or URL from the model or a saved transcript. */
export function sourceLinks(input: unknown): WhaleSource[] {
  if (!Array.isArray(input)) return []
  const refs = new Map<string, WhaleSource>()
  for (const item of input) {
    if (!item || typeof item !== 'object') continue
    const { kind, id, revision } = item as WhaleSource
    if (!kinds.has(kind) || typeof id !== 'string' || !/^[a-zA-Z0-9_.:-]{1,160}$/.test(id)
      || typeof revision !== 'string' || !/^[a-f0-9]{64}$/.test(revision)) continue
    refs.set(kind + '.' + id, { kind, id, revision })
    if (refs.size >= 6) break
  }
  return [...refs.values()]
}
