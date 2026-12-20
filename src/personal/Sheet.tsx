import { useEffect, useId, useRef, type ReactNode } from 'react'
import { pageState } from './history'
import { X } from 'lucide-react'
import { useLanguage } from '../i18n'

/** Native dialog gives keyboard and screen-reader focus containment. A system Back closes only this sheet. */
export function Sheet({ title, children, onClose, busy = false }: {
  title: string; children: ReactNode; onClose: () => void; busy?: boolean
}) {
  const dialog = useRef<HTMLDialogElement>(null)
  const titleId = useId()
  const callback = useRef(onClose)
  const en = useLanguage() === 'en'
  const saving = useRef(busy)
  saving.current = busy
  callback.current = onClose
  useEffect(() => {
    const tick = window.requestAnimationFrame(() => {
      const node = dialog.current
      if (node) node.scrollTop = 0
      node?.querySelector<HTMLElement>('[data-focus]')?.focus({ preventScroll: true })
    })
    return () => window.cancelAnimationFrame(tick)
  }, [title])
  useEffect(() => {
    const node = dialog.current
    const previous = document.activeElement
    if (node?.showModal) node.showModal()
    else node?.setAttribute('open', '')
    const token = 'whale-sheet-' + Date.now() + Math.random()
    const state = { ...pageState(), personalPanel: token }
    let entered = false
    // Delaying by one frame keeps the StrictMode test mount out of the back stack.
    const enter = window.requestAnimationFrame(() => {
      try { window.history.pushState(state, ''); entered = true } catch { /* Embedded or restricted browser */ }
    })
    const back = () => {
      if (entered && pageState().personalPanel !== token) {
        if (saving.current) {
          try { window.history.pushState(state, ''); return } catch { /* Allow back if the host refuses. */ }
        }
        entered = false
        callback.current()
      }
    }
    window.addEventListener('popstate', back)
    return () => {
      window.cancelAnimationFrame(enter)
      window.removeEventListener('popstate', back)
      if (entered && pageState().personalPanel === token) window.history.back()
      node?.close?.()
      if (previous instanceof HTMLElement && previous.isConnected) previous.focus({ preventScroll: true })
    }
  }, [])
  return <dialog className="tide-sheet" aria-labelledby={titleId} ref={dialog}
    onCancel={event => { event.preventDefault(); if (!busy) onClose() }}
    onClick={event => { if (event.target === event.currentTarget && !busy) onClose() }}>
    <div className="tide-sheet-body">
      <header><h2 id={titleId}>{title}</h2><button type="button" disabled={busy} className="tide-icon"
        aria-label={en ? 'Close' : '关闭'} onClick={onClose}><X size={20}/></button></header>
      {children}
    </div>
  </dialog>
}
