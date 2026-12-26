import { useEffect, useRef, useState } from 'react'
import { Bookmark, Check } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { RuntimeBridge, WhaleNativeChatStep } from '../platform/types'

type State = 'loading' | 'pending' | 'confirmed' | 'dismissed' | 'unavailable' | 'error'
type Current = { state: State; text?: string; previous?: string }

function Review({ bridge, id, revision, manage }: {
  bridge: RuntimeBridge; id: string; revision: string; manage: () => void
}) {
  const en = useLanguage() === 'en'
  const [current, set] = useState<Current>({ state: 'loading' })
  const [busy, working] = useState(false)
  const [draft, edit] = useState<string>()
  const [retry, refresh] = useState(0)
  const lock = useRef(false)
  const generation = useRef(0)
  useEffect(() => {
    let active = true
    const load = () => {
      if (lock.current) return
      const ticket = ++generation.current
      if (document.hidden) { set({ state: 'loading' }); return }
      void bridge.companionDashboard({ operation: 'personalMemory', action: 'read', id, revision })
        .then(result => {
          if (!active || ticket !== generation.current) return
          if (result.state === 'pending' && typeof result.text === 'string' && result.text.trim()) {
            set({ state: 'pending', text: result.text, previous: typeof result.previous === 'string' ? result.previous : undefined })
          } else {
            set({ state: result.state === 'confirmed' ? 'confirmed' : 'unavailable' })
          }
        }).catch(() => { if (active && ticket === generation.current) set({ state: 'error' }) })
    }
    load()
    document.addEventListener('visibilitychange', load)
    window.addEventListener('whale:memory-changed', load)
    return () => {
      active = false
      document.removeEventListener('visibilitychange', load)
      window.removeEventListener('whale:memory-changed', load)
    }
  }, [bridge, id, revision, retry])

  async function choose(action: 'approve' | 'dismiss') {
    if (lock.current || current.state !== 'pending') return
    lock.current = true
    const ticket = ++generation.current
    working(true)
    try {
      const result = await bridge.companionDashboard({ operation: 'personalMemory', action, id, revision,
        ...(draft !== undefined && action === 'approve' ? { text: draft.trim() } : {}) })
      if (ticket !== generation.current) return
      set({ state: result.state === 'confirmed' || result.state === 'dismissed' ? result.state : 'unavailable' })
      window.dispatchEvent(new Event('whale:memory-changed'))
    } catch {
      if (ticket === generation.current) set({ state: 'error' })
    } finally {
      lock.current = false
      working(false)
    }
  }
  if (current.state === 'loading') return null
  return <section className="whale-memory-review" aria-label={en ? 'Memory' : '记忆'}>
    {current.state === 'pending'
      ? <>
        <strong><Bookmark size={16} aria-hidden="true"/>{current.previous
          ? en ? 'Update memory?' : '要更新这条记忆吗？'
          : en ? 'Remember this?' : '这样记，可以吗？'}</strong>
        {current.previous && <p className="memory-review-previous" dir="auto">
          <small>{en ? 'Currently saved' : '原先记的是'}</small> {current.previous}
        </p>}
        {draft === undefined ? <p dir="auto">{current.text}</p> : <textarea
          className="memory-review-edit" dir="auto" rows={3} aria-label={en ? 'Edit memory' : '修改记忆'}
          maxLength={600} disabled={busy} value={draft} onChange={event => edit(event.target.value)}/>}

        <div>
          <button type="button" disabled={busy || (draft !== undefined && !draft.trim())} className="is-primary" onClick={() => void choose('approve')}>
            <Check size={14} aria-hidden="true"/>{current.previous
              ? en ? 'Update' : '确认更新'
              : en ? 'Remember' : '确认记住'}
          </button>
          <button type="button" disabled={busy} onClick={() => void choose('dismiss')}>{current.previous ? en ? 'Keep original' : '保留原来的' : en ? 'Discard' : '不用记'}</button>
          <button type="button" disabled={busy} onClick={() => edit(draft === undefined ? current.text : undefined)}>
            {draft === undefined ? (en ? 'Edit' : '修改') : (en ? 'Cancel edit' : '取消修改')}
          </button>
        </div>
      </>
      : <div role="status">
        {current.state === 'confirmed' && <><Check size={16} aria-hidden="true"/>{en ? 'Saved to memory' : '已记住'}</>}
        {current.state === 'dismissed' && (en ? 'Discarded' : '已放弃这条记忆')}
        {current.state === 'unavailable' && (en ? 'Memory changed or removed' : '这条记忆已更改或移除')}
        {current.state === 'error' && <button type="button" onClick={() => refresh(n => n + 1)}>
          {en ? 'Check memory again' : '重新核对记忆'}
        </button>}
        <button type="button" onClick={manage}>{en ? 'View memory' : '查看记忆'}</button>
      </div>}
  </section>
}

export function MemoryReview({ steps, bridge, manage }: {
  steps: WhaleNativeChatStep[]; bridge: RuntimeBridge; manage: () => void
}) {
  const refs = new Map<string, string>()
  for (const step of steps) {
    if (step.ok && step.tool === 'whale_memory_save' && step.memory?.pending === true &&
        step.detail && /^[a-f0-9-]{36}$/.test(step.detail) && /^[a-f0-9]{64}$/.test(step.memory.revision)) {
      refs.set(step.detail, step.memory.revision)
    }
  }
  return <>{[...refs].map(([id, revision]) =>
    <Review key={id + revision} bridge={bridge} id={id} revision={revision} manage={manage}/>)}</>
}
