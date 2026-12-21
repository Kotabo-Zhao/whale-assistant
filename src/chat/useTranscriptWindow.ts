import { useLayoutEffect, useMemo, useRef, useState, type HTMLAttributes } from 'react'
import { batchStart, historyRange, pageHistory, type HistoryRange } from './transcriptWindow'
import type { WhaleChatMessage } from './whaleMessageParts'

/** Own the reading cursor separately from the full, immutable transcript.
 * A search hit and a user paging through history both suspend following live replies. */
export function useTranscriptWindow(id: string, rows: WhaleChatMessage[], visible: boolean, streaming: boolean) {
  const list = useRef<HTMLDivElement>(null)
  const [range, setRange] = useState<HistoryRange | null>(null)
  const [away, setAway] = useState(false)
  const following = useRef(true)
  const anchor = useRef<{ row: HTMLElement; y: number }>()
  const target = useRef<{ id: string; message: string }>()
  const lastGesture = useRef(-Infinity)
  const touchStart = useRef(0)
  const skipUntil = useRef(0)
  const tail = useMemo(() => batchStart(rows, rows.length), [rows])
  const current = range?.id === id && range.start < rows.length ? range : null
  const begin = current?.start ?? tail
  const end = Math.min(current?.end ?? rows.length, rows.length)
  const latest = () => {
    following.current = true
    target.current = undefined
    anchor.current = undefined
    lastGesture.current = -Infinity
    setRange(null)
    setAway(false)
    const el = list.current
    if (el) el.scrollTop = el.scrollHeight
  }
  const focus = (session: string, messages: WhaleChatMessage[], index: number) => {
    const message = messages[index]?.id
    if (!message) { latest(); return }
    following.current = false
    target.current = { id: session, message }
    setRange(historyRange(session, messages, index))
    setAway(index < messages.length - 1)
  }
  const page = (older: boolean) => {
    const el = list.current
    if (!el || anchor.current || (older ? !begin : end === rows.length)) return
    const next = pageHistory(id, rows, begin, end, older)
    const top = el.getBoundingClientRect().top
    const candidates = Array.from(el.querySelectorAll<HTMLElement>('article[id]'))
    const retained = older ? candidates : candidates.slice(Math.max(0, next.start - begin))
    const row = retained.find(item => item.getBoundingClientRect().bottom > top) ?? retained[0]
    if (row) anchor.current = { row, y: row.getBoundingClientRect().top }
    following.current = false
    setRange(next)
  }

  useLayoutEffect(() => {
    if (target.current?.id === id) return
    following.current = true
    lastGesture.current = -Infinity
    setRange(null)
    setAway(false)
  }, [id])

  useLayoutEffect(() => {
    const el = list.current
    if (!el || !visible) return
    const pin = () => {
      if (!following.current) return
      const bottom = el.scrollHeight - el.clientHeight
      if (Math.abs(bottom - el.scrollTop) < 1) return
      skipUntil.current = performance.now() + 80
      el.scrollTop = bottom
    }
    const previous = anchor.current
    anchor.current = undefined
    if (target.current?.id === id) {
      const row = document.getElementById('chat-' + target.current.message)
      target.current = undefined
      skipUntil.current = performance.now() + 80
      row?.scrollIntoView?.({ block: 'center' })
      row?.focus({ preventScroll: true })
    } else if (previous?.row.isConnected) {
      skipUntil.current = performance.now() + 45
      el.scrollTop += previous.row.getBoundingClientRect().top - previous.y
    } else pin()
    // Covers late image/formula sizing, keyboard insets and streaming deltas
    // without scheduling two forced layouts on every streamed token.
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(pin)
    observer.observe(el)
    for (const node of el.querySelectorAll('.whale-msg')) observer.observe(node)
    return () => observer.disconnect()
  }, [id, visible, rows, range, streaming])

  const gesture = () => {
    lastGesture.current = performance.now()
    skipUntil.current = 0
  }
  const scroll: HTMLAttributes<HTMLDivElement> = {
    onPointerDown: gesture,
    onTouchStart(event) { gesture(); touchStart.current = event.touches[0]?.clientY ?? 0 },
    onTouchMove(event) {
      gesture()
      if ((event.touches[0]?.clientY ?? 0) - touchStart.current > 10) following.current = false
    },
    onWheel(event) { gesture(); if (event.deltaY < 0) following.current = false },
    onKeyDown: gesture,
    onScroll(event) {
      const now = performance.now()
      if (now < skipUntil.current || !visible) return
      const el = event.currentTarget
      const distance = el.scrollHeight - el.scrollTop - el.clientHeight
      const recent = now - lastGesture.current < 1200
      if (!recent && following.current) return
      following.current = end === rows.length && distance <= 90
      setAway(end < rows.length || distance > 180)
      if (!recent) return
      // Hold the first rendered row while someone is reading and a new turn arrives.
      if (!following.current && !current && el.scrollTop >= 110) setRange({ id, start: begin })
      if (el.scrollTop < 110 && begin && !following.current) page(true)
      else if (distance < 110 && end < rows.length) page(false)
    },
  }
  return { begin, end, list, scroll, earlier: () => page(true), newer: () => page(false),
    latest, focus, away: away || end < rows.length }
}
