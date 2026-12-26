import { useEffect, useMemo, useRef, useState } from 'react'
import type { RuntimeBridge } from '../platform/types'
import { clockText, createReminder, localInput, relativeTime } from './daybook'
import { localDraft, type LocalDraft } from './localDraft'
import { quickAction } from './quickAction'
import { saveLocal, type LocalReceipt } from './localSave'
import { invalidateDayBook } from './useDayBook'

type Options = {
  bridge: RuntimeBridge
  session: string
  source: string
  enabled: boolean
  en: boolean
  review: (draft: LocalDraft) => void
  clear: (source: string) => void
}

function describe(draft: LocalDraft, en: boolean) {
  if (draft.panel === 'todo') return en ? 'Add to my to-dos' : '添加到待办'
  if (draft.panel === 'note') return en ? 'Save to library' : '存入资料库'
  if (draft.repeat === 'weekly') {
    const day = new Date(draft.at).toLocaleDateString(en ? 'en-US' : 'zh-CN', { weekday: en ? 'long' : 'short' })
    return (en ? 'Every ' : '每') + day + ' ' + clockText(draft.at)
  }
  if (draft.repeat) return (en ? 'Daily ' : '每天 ') + clockText(draft.at)
  if (draft.at <= Date.now()) return en ? 'Time passed · Edit' : '时间已过，点此修改'
  return relativeTime(draft.at, Date.now(), en, true)
}

/** Explicit composer submissions only. Never execute voice, model or shared text on arrival. */
export function useComposerAction({ bridge, session, source, enabled, en, review, clear }: Options) {
  const [busy, setBusy] = useState(false)
  const [receipt, setReceipt] = useState<(LocalReceipt & { session: string }) | null>(null)
  const [dismissed, dismiss] = useState(false)
  const inFlight = useRef(false)
  const latest = useRef({ session, source, enabled })
  latest.current = { session, source, enabled }
  const [clock, setClock] = useState(0)
  // Anchor calendar words such as “tomorrow” to the text the user saw. Only
  // relative durations count from submission. Expiry must never turn Save into Send.
  const typed = useMemo(() => ({ session, draft: localDraft(source, Date.now()) }), [session, source])
  useEffect(() => { dismiss(false) }, [source, session])
  const draft = useMemo(() => {
    if (!enabled || dismissed) return null
    const original = typed.draft
    return original?.panel === 'remind' && original.offsetMs
      ? { ...original, at: Math.max(original.at, clock + original.offsetMs) } : original
  }, [enabled, typed, dismissed, clock])
  const reminder = draft?.panel === 'remind'
  const shortcut = useMemo(() => enabled && !dismissed && !draft ? quickAction(source, en) : undefined,
    [enabled, dismissed, draft, source, en])
  useEffect(() => {
    if (!reminder) return
    let timer: number
    const tick = () => {
      window.clearTimeout(timer)
      if (document.hidden) return
      setClock(Date.now())
      timer = window.setTimeout(tick, 60_030 - Date.now() % 60_000)
    }
    tick()
    document.addEventListener('visibilitychange', tick)
    return () => {
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', tick)
    }
  }, [reminder])
  useEffect(() => {
    if (!receipt) return
    const timer = window.setTimeout(() => setReceipt(null), receipt.undo ? 10_000 : 5_000)
    return () => window.clearTimeout(timer)
  }, [receipt])
  const publish = (result: LocalReceipt) => {
    setReceipt({ ...result, session })
    invalidateDayBook(bridge)
    window.dispatchEvent(new CustomEvent('whale:ui-refresh'))
  }
  const save = async () => {
    if (!draft || inFlight.current) return
    if (latest.current.session !== session || latest.current.source !== source || !latest.current.enabled) return
    inFlight.current = true
    setBusy(true)
    try {
      let request: Record<string, unknown>
      let text: string
      if (draft.panel === 'remind') {
        const now = Date.now()
        const current = draft.offsetMs ? { ...draft, at: now + draft.offsetMs } : draft
        if (localInput(current.at) !== localInput(draft.at)) {
          review(current)
          return
        }
        const reminder = createReminder(current.title, localInput(current.at), current.repeat ?? 'once', now, current.at)
        if (!reminder) { review(current); return }
        request = reminder
        text = (en ? 'Saved · ' : '已保存 · ') + describe(current, en)
      } else if (draft.panel === 'todo') {
        request = { operation: 'taskAdd', text: draft.title }
        text = en ? 'Added to your to-dos.' : '已添加到待办。'
      } else {
        request = { operation: 'knowledgeAdd', text: draft.title }
        text = en ? 'Saved to your library.' : '已存入资料库。'
      }
      const result = await saveLocal(bridge, request, text, en)
      if (result.ok && latest.current.session === session && latest.current.source === source) clear(source)
      publish(result)
    } finally {
      inFlight.current = false
      setBusy(false)
    }
  }
  const undo = async () => {
    if (inFlight.current || receipt?.session !== session || !receipt.undo) return
    inFlight.current = true
    setBusy(true)
    try {
      const task = receipt.undo.operation === 'taskDelete'
      const text = task ? (en ? 'To-do removed.' : '已撤销待办。') : (en ? 'Reminder undone.' : '已撤销提醒。')
      const result = await saveLocal(bridge, receipt.undo, text, en)
      const error = task ? (en ? 'Check your to-do list before removing this item.' : '未能撤销，请查看最新待办。')
        : (en ? 'Check the latest reminder before removing it.' : '未能撤销，请查看最新提醒。')
      publish(result.ok ? { ok: true, text } : { ok: false, text: error })
    } finally {
      inFlight.current = false
      setBusy(false)
    }
  }
  return {
    draft, shortcut, busy, save, undo, publish, dismissed, dismiss: () => dismiss(true), close: () => setReceipt(null),
    receipt: receipt?.session === session ? receipt : null,
    label: draft ? describe(draft, en) : '',
  }
}
