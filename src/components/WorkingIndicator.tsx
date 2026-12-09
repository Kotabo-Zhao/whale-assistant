import { useEffect, useState } from 'react'
import { isWorkPhrase, localizeWorkLine, phraseCategory, type WorkPhrase } from '../chat/workingStatus'
import { t } from '../i18n'
import { useInterfaceStyle } from '../theme'
import { AgentStatusIcon } from './AgentStatusIcon'
import { ProceduralWaitingBot, type ProceduralBotStyle } from './ProceduralWaitingBot'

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
  const iconCategory = category || phraseCategory(phrase)
  const cleanDetail = (detail || '').trim()
  const useProceduralBot = style === 'simple' || style === 'cute' || style === 'phantom' || style === 'pixel'
  return (
    <div className={`whale-live-presence-wrap${reduced ? ' is-reduced-motion' : ''}`}>
      <div className={`whale-grok-status-row is-style-${style}${reduced ? ' is-reduced-motion' : ' is-shimmering'}`}>
        <span className={`whale-grok-status-icon${useProceduralBot ? ' is-procedural' : ''}`} aria-hidden="true">
          {useProceduralBot ? (
            <ProceduralWaitingBot style={style as ProceduralBotStyle} category={iconCategory} phrase={phrase} reduced={reduced} />
          ) : (
            <AgentStatusIcon style={style} category={iconCategory} />
          )}
        </span>
        <span className="whale-grok-status-label" aria-live="polite">{localizeWorkLine(phrase)}</span>
        {cleanDetail && (
          <span className="whale-grok-status-detail" aria-hidden="true">
            · {cleanDetail}
          </span>
        )}
        {style === 'pixel' ? (
          <span className="whale-pixel-atb-bar" aria-hidden="true">
            <span className="whale-pixel-atb-label">ATB</span>
            <span className="whale-pixel-atb-track"><i /></span>
          </span>
        ) : (
          <span className="whale-status-pulse-dots" aria-hidden="true">
            <i />
            <i />
            <i />
          </span>
        )}
      </div>
    </div>
  )
}
