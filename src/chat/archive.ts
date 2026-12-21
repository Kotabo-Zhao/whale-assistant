import type { WhaleChatSession } from '../screens/WhaleChatScreen'
import type { WhaleChatMessage } from './whaleMessageParts'

export type Draft = { text: string; images: string[]; files: NonNullable<WhaleChatMessage['files']> }
export type Snapshot = { sessions: WhaleChatSession[]; activeSessionId: string; drafts: Record<string, Draft> }
type Index = { ids: string[]; activeSessionId: string; recent?: string[] }

export function buildIndex(sessions: WhaleChatSession[], activeSessionId: string): Index {
  // The home screen only needs IDs for the task lookup. Keep messages and drafts in the archive.
  const recent = sessions.filter(s => !s.trashed).sort((a, b) => b.updatedAt - a.updatedAt)
    .slice(0, 24).map(s => s.id)
  return { ids: sessions.map(s => s.id), activeSessionId, recent }
}

export function recovered(s: WhaleChatSession): WhaleChatSession {
  if (!s.messages.some(m => m.delivery === 'queued' || m.delivery === 'sending')) return s
  return { ...s, messages: s.messages.map(m =>
    m.delivery === 'queued' || m.delivery === 'sending' ? { ...m, delivery: 'unknown', local: true } : m) }
}

export function alternate(current: WhaleChatMessage, next: WhaleChatMessage): WhaleChatMessage {
  const plain = { ...current, variants: undefined }
  return { ...next, variants: [...(current.variants ?? [plain]), next] }
}

export function selectAnswer(m: WhaleChatMessage, delta: number) {
  const versions = m.variants
  if (!versions?.length) return m
  const i = versions.findIndex(v => v.id === m.id)
  return { ...versions[(i + delta + versions.length) % versions.length], variants: versions }
}

function request<T>(op: IDBRequest<T>) {
  return new Promise<T>((resolve, reject) => {
    op.onsuccess = () => resolve(op.result)
    op.onerror = () => reject(op.error ?? new Error('Archive unavailable'))
  })
}

async function openHistoryDb() {
  const op = indexedDB.open('whale-chat-history', 1)
  op.onupgradeneeded = () => op.result.createObjectStore('chat')
  const db = await request(op)
  db.onversionchange = () => db.close()
  return db
}

function readIndex(db: IDBDatabase) {
  const store = db.transaction('chat').objectStore('chat')
  return request(store.get('index') as IDBRequest<Index | undefined>)
}

export async function recentArchiveIds() {
  if (typeof indexedDB === 'undefined') return
  const db = await openHistoryDb()
  try {
    const index = await readIndex(db)
    // 1.0.0 wrote only ids and activeSessionId. No need to open every conversation at startup.
    return (index?.recent ?? index?.ids)?.filter(id => /^[A-Za-z0-9_.-]{1,200}$/.test(id)).slice(0, 24)
  } finally {
    db.close()
  }
}

export async function openArchive() {
  const db = await openHistoryDb()
  try {
    const index = await readIndex(db)
    let initial: Snapshot | undefined
    let persisted: Snapshot | undefined
    if (index) {
      if (!index.ids.length) throw new Error('Empty chat index')
      const data = db.transaction('chat').objectStore('chat')
      const rows = await Promise.all(index.ids.map(async id => {
        const [session, draft] = await Promise.all([
          request<WhaleChatSession>(data.get('s:' + id) as IDBRequest<WhaleChatSession>), request<Draft | undefined>(data.get('d:' + id) as IDBRequest<Draft | undefined>),
        ])
        if (!session || session.id !== id || !Array.isArray(session.messages)) throw new Error('Missing chat record')
        return { session, draft }
      }))
      const selected = rows.find(r => r.session.id === index.activeSessionId && !r.session.trashed)
        ?? rows.find(r => !r.session.trashed)
      if (!selected) throw new Error('Missing active conversation')
      const sessions = rows.map(r => r.session)
      const drafts = Object.fromEntries(rows.flatMap(r => r.draft ? [[r.session.id, r.draft]] : [])) as Record<string, Draft>
      const restored = sessions.map(recovered)
      persisted = { activeSessionId: index.activeSessionId, sessions, drafts }
      const unchanged = index.recent && restored.every((row, i) => row === sessions[i])
      initial = { activeSessionId: selected.session.id, sessions: unchanged ? sessions : restored, drafts }
    }
    return new Archive(db, initial, persisted)
  } catch (error) {
    db.close()
    throw error
  }
}

export class Archive {
  private chain = Promise.resolve()
  constructor(private db: IDBDatabase, readonly initial?: Snapshot, private previous = initial) {}
  close() { void this.chain.then(() => this.db.close()) }
  save(next: Snapshot) {
    const commit = this.chain.then(() => this.write(next))
    this.chain = commit.catch(() => {})
    return commit
  }
  private async write(next: Snapshot) {
    const prev = this.previous
    // Reading history must not serialize every transcript and image again. A draft map
    // may be reconstructed by React but its unchanged entries retain their identity.
    const indexChanged = !prev || prev.sessions !== next.sessions || prev.activeSessionId !== next.activeSessionId
    if (!indexChanged && (prev.drafts === next.drafts ||
      next.sessions.every(s => prev.drafts[s.id] === next.drafts[s.id]))) return
    const old = new Map(prev?.sessions.map(s => [s.id, s]))
    const tx = this.db.transaction('chat', 'readwrite', { durability: 'strict' })
    const store = tx.objectStore('chat')
    const done = new Promise<void>((resolve, reject) => {
      tx.oncomplete = () => resolve()
      tx.onabort = () => reject(tx.error ?? new Error('Chat storage failed'))
    })
    try {
      for (const s of next.sessions) {
        if (old.get(s.id) !== s) {
          store.put({ ...s, messages: s.messages.map(m => ({
            ...m, reasoning: undefined, reasoningMs: undefined,
          })) }, 's:' + s.id)
        }
        old.delete(s.id)
        const draft = next.drafts[s.id]
        if (!prev || draft !== prev.drafts[s.id]) {
          if (draft?.text || draft?.images.length || draft?.files.length) store.put(draft, 'd:' + s.id)
          else store.delete('d:' + s.id)
        }
      }
      for (const id of old.keys()) {
        store.delete('s:' + id)
        store.delete('d:' + id)
      }
      if (indexChanged) {
        store.put(buildIndex(next.sessions, next.activeSessionId), 'index')
      }
    } catch {
      tx.abort()
    }
    await done
    this.previous = next
  }
}
