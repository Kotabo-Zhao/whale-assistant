import { useEffect, useState } from 'react'
import { signals, isWorkPhrase, localizeWorkLine, phraseCategory, type WorkPhrase } from '../chat/workingStatus'
import { t } from '../i18n'
import { useInterfaceStyle } from '../theme'
import { WorkSignal } from './WorkSignal'
import { ProceduralWaitingBot } from './ProceduralWaitingBot'

function usePrefersReducedMotion(): boolean {
  const [reduced, setReduced] = useState(() => {
    if (typeof window.matchMedia !== 'function') return false
    return window.matchMedia('(prefers-reduced-motion: reduce)').matches
  })
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return
    const query = window.matchMedia('(prefers-reduced-motion: reduce)')
    const sync = () => setReduced(query.matches)
    sync()
    query.addEventListener?.('change', sync)
    return () => query.removeEventListener?.('change', sync)
  }, [])
  return reduced
}

/**
 * 工作时只留一行状态。秒数不放进朗读区域，避免每一跳都被读出来。
 * 正文一开始流式输出，这一行就收起来，只在旁边留一个不朗读的用时。
 */
export function WorkingIndicator({
  label,
  detail,
  category,
  active,
  elapsedSec = 0,
}: {
  label: string
  detail?: string
  category?: string
  active: boolean
  elapsedSec?: number
}) {
  const style = useInterfaceStyle()
  const reduced = usePrefersReducedMotion()
  if (!active) {
    if (elapsedSec <= 0) return null
    return <p className="whale-work-elapsed" aria-hidden="true">{t('用时 {0}s', elapsedSec)}</p>
  }
  const phrase: WorkPhrase = isWorkPhrase(label) ? label : '正在想'
  const iconCategory = phrase === '正在停下来' || phrase === '正在调整' ? 'thinking' : category || phraseCategory(phrase)
  const cleanDetail = detail === phrase ? '' : (detail || '').trim()
  return (
    <div className={`whale-live-presence-wrap${reduced ? ' is-reduced-motion' : ''}`}>
      <div data-work={signals[phrase]} className={`whale-grok-status-row is-style-${style}${reduced ? ' is-reduced-motion' : ' is-shimmering'}`}>
        <span className="whale-grok-status-icon is-procedural" aria-hidden="true">
          <ProceduralWaitingBot style={style} category={iconCategory} phrase={phrase} reduced={reduced} />
        </span>
        <span className="work-caption">
          <span className="whale-grok-status-label" aria-live="polite" aria-atomic="true">{localizeWorkLine(phrase)}</span>
          {cleanDetail && <span className="whale-grok-status-detail" aria-hidden="true">{cleanDetail}</span>}
        </span>
        <WorkSignal phrase={phrase} />
      </div>
    </div>
  )
}
