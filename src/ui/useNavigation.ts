import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { isAppView, type AppView, type PrimaryDestination } from './appNavigation'
import { pageState } from '../personal/history'

const root: AppView = 'whale-chat'
const url = (view: AppView) => location.pathname + location.search + (view === root ? '' : '#' + view)
const layers = new Set<string>()
let layerId = 0

export function routeFrom(state: Record<string, unknown>, hash: string): AppView {
  const fragment = hash.replace(/^#/, '')
  return isAppView(state.dshView) ? state.dshView : isAppView(fragment) ? fragment : root
}

export function useNavigation() {
  const [activeView, render] = useState<AppView>(root)
  const activeViewRef = useRef<AppView>(root)
  const returning = useRef(false)
  const pendingTab = useRef<PrimaryDestination | null>(null)
  const replaceActiveView = useCallback((next: AppView) => {
    if (!isAppView(next)) return
    const { parent, routeDepth } = pageState()
    const state = isAppView(parent) && parent !== next && next !== root ? { dshView: next, parent, routeDepth } : { dshView: next }
    history.replaceState(state, '', url(next))
    activeViewRef.current = next
    render(next)
  }, [])
  const backToView = useCallback((fallback: AppView = root) => {
    if (returning.current) return
    const { parent, whaleLayer, whaleKnowledgeView } = pageState()
    if (isAppView(parent) || whaleLayer || whaleKnowledgeView) {
      returning.current = true
      history.back()
    } else if (activeViewRef.current !== fallback) {
      replaceActiveView(fallback)
    }
  }, [replaceActiveView])
  const setActiveView = useCallback((next: AppView) => {
    const current = activeViewRef.current
    if (!isAppView(next) || current === next || returning.current) return
    const entry = pageState()
    if (!entry.whaleLayer && entry.parent === next && !entry.whaleKnowledgeView) {
      backToView(next)
      return
    }
    const depth = typeof entry.routeDepth === 'number' ? entry.routeDepth : 0
    if (next === root && depth > 0) {
      // A link from a nested task or note returns to the one existing chat.
      const note = entry.whaleKnowledgeView as { depth?: number } | undefined
      const noteDepth = typeof note?.depth === 'number' ? note.depth : 0
      returning.current = true
      history.go(-(depth + noteDepth + (entry.whaleLayer ? 1 : 0)))
      return
    }
    const state = { dshView: next, parent: current, routeDepth: depth + 1, ...(next === 'plugins' && current === 'tools' && { toolsParent: true }) }
    // Opening a destination from a sheet consumes its entry. Back never revives a stale sheet.
    if (entry.whaleLayer) history.replaceState(state, '', url(next))
    else history.pushState(state, '', url(next))
    activeViewRef.current = next
    render(next)
  }, [backToView])

  // Tabs are peers. A long sequence of switches needs a single Back to return to Whale.
  // If a conversation was open, return to it with its draft and reading position.
  const selectTab = useCallback((tab: PrimaryDestination) => {
    const current = activeViewRef.current
    if (current === tab || returning.current) return
    const { parent, whaleLayer, whaleKnowledgeView } = pageState()
    if (whaleLayer) return
    if (current === root || tab === root) {
      setActiveView(tab)
    } else if (parent === root && !whaleKnowledgeView) {
      replaceActiveView(tab)
    } else {
      // A wide sidebar can be used from inside a detail. Unwind to chat first
      // so Back from the new tab cannot reopen a stale stack of details.
      pendingTab.current = tab
      setActiveView(root)
    }
  }, [replaceActiveView, setActiveView])

  useLayoutEffect(() => {
    history.replaceState({ dshView: root }, '', url(root))
    const restore = () => {
      returning.current = false
      const state = { ...pageState() }
      const next = routeFrom(state, location.hash)
      const expired = typeof state.whaleLayer === 'string' && !layers.has(state.whaleLayer)
      if (expired) delete state.whaleLayer
      if (expired || state.dshView !== next || location.pathname + location.search + location.hash !== url(next)) {
        history.replaceState({ ...state, dshView: next }, '', url(next))
      }
      activeViewRef.current = next
      const tab = pendingTab.current
      pendingTab.current = null
      if (tab && next === root) setActiveView(tab)
      else render(next)
    }
    const onSystemBack = (event: Event) => {
      const { parent, whaleLayer, whaleKnowledgeView } = pageState()
      if (!returning.current && activeViewRef.current === root && !parent && !whaleLayer && !whaleKnowledgeView) return
      event.preventDefault()
      backToView()
    }
    window.addEventListener('whale:system-back', onSystemBack)
    window.addEventListener('popstate', restore)
    return () => {
      window.removeEventListener('whale:system-back', onSystemBack)
      window.removeEventListener('popstate', restore)
    }
  }, [backToView, setActiveView])
  return { activeView, activeViewRef, setActiveView, replaceActiveView, backToView, selectTab }
}

/** One Back entry per surface, shared by native dialogs and in-page panels. */
export function useBackLayer(open: boolean, close: () => void, busy = false) {
  const latest = useRef({ close, busy })
  latest.current = { close, busy }
  useLayoutEffect(() => {
    if (!open) return
    const token = 'panel-' + ++layerId
    const owner = pageState()
    let active = false
    const enter = () => {
      if (pageState().dshView !== owner.dshView) return
      try {
        history.pushState({ ...pageState(), whaleLayer: token }, '')
        active = true
        layers.add(token)
      } catch { /* A restricted WebView can still close the visible panel. */ }
    }
    let disposed = false
    // Strict Mode mounts effects twice. Do not allocate a phantom Back entry.
    queueMicrotask(() => { if (!disposed) enter() })
    const pop = () => {
      if (!active || pageState().whaleLayer === token) return
      const destination = pageState().whaleLayer
      if (typeof destination === 'string') {
        const stack = [...layers]
        if (stack.indexOf(destination) > stack.indexOf(token)) return
      }
      if (latest.current.busy) { enter(); return }
      active = false
      latest.current.close()
    }
    window.addEventListener('popstate', pop)
    return () => {
      disposed = true
      layers.delete(token)
      window.removeEventListener('popstate', pop)
      if (active && pageState().whaleLayer === token) history.back()
    }
  }, [open])
}

export function useEdgeBack(enabled: boolean, back: () => void) {
  useEffect(() => {
    if (!enabled) return
    let start: { x: number; y: number } | undefined
    const down = (e: TouchEvent) => {
      const point = e.touches[0]
      start = e.touches.length === 1 && point.clientX <= 24
        ? { x: point.clientX, y: point.clientY } : undefined
    }
    const cancel = () => { start = undefined }
    const up = (e: TouchEvent) => {
      const point = e.changedTouches[0]
      if (start && point && point.clientX - start.x > 76 && Math.abs(point.clientY - start.y) < 46) back()
      cancel()
    }
    window.addEventListener('touchstart', down, { passive: true })
    window.addEventListener('touchend', up, { passive: true })
    window.addEventListener('touchcancel', cancel, { passive: true })
    return () => {
      window.removeEventListener('touchstart', down)
      window.removeEventListener('touchend', up)
      window.removeEventListener('touchcancel', cancel)
    }
  }, [enabled, back])
}
