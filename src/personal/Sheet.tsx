import { useEffect, useId, useRef, type ReactNode } from 'react'
import { useBackLayer } from '../ui/useNavigation'
import { X } from 'lucide-react'
import { useLanguage } from '../i18n'

/** Native dialog gives keyboard and screen-reader focus containment. A system Back closes only this sheet. */
export function Sheet({ title, children, onClose, busy = false, manageBack = true }: {
  title: string; children: ReactNode; onClose: () => void; busy?: boolean; manageBack?: boolean
}) {
  const dialog = useRef<HTMLDialogElement>(null)
  const titleId = useId()
  const en = useLanguage() === 'en'
  useBackLayer(manageBack, onClose, busy)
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
    return () => {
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
