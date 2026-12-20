import { Brain } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import {
  type ThinkingPreference,
  explicitThinkingEffort,
  parseThinkingEffort,
  saveThinkingPreference,
} from '../chat/thinkingIntensity'
import { t } from '../i18n'
import { runtimeBridge } from '../platform/native'

const LEVELS: ReadonlyArray<{ id: ThinkingPreference; label: string; hint: string }> = [
  { id: 'auto', label: '自动选择', hint: '日常快答，难题多想一会儿' },
  { id: 'none', label: '关闭思考', hint: '不进行思考，直接回答' },
  { id: 'low', label: '低强度', hint: '简短想一下再回答' },
  { id: 'high', label: '高强度', hint: '认真想清楚再回答' },
  { id: 'max', label: '最强思考', hint: '把思考拉到上限，回答更慢' },
]

/**
 * 设置里的思考强度。中文是界面原文；英文走 `t()`。
 * 本机 localStorage 与原生偏好一起写，对话请求和后台任务读的是同一档。
 */
export function ThinkingIntensitySettings() {
  const [effort, setEffort] = useState<ThinkingPreference>(() => explicitThinkingEffort() ?? 'auto')
  const [failed, setFailed] = useState(false)
  const [pending, setPending] = useState(false)
  const chosen = useRef(false)

  useEffect(() => {
    let cancelled = false
    const load = runtimeBridge.getThinkingEffort
    if (!load) return undefined
    void load().then(result => {
      if (cancelled || chosen.current) return
      const parsed = parseThinkingEffort(result?.effort)
      // 原生还没存过时，read() 也会报默认的高。不能把这个默认写回本机，
      // 否则下一次对话会把「没选过」变成「选了高」，桌宠短回复的旧行为就被改掉。
      if (result?.saved === true && parsed) {
        saveThinkingPreference(parsed)
        setEffort(parsed)
        return
      }
      const local = explicitThinkingEffort()
      if (result?.saved === false && local) {
        void runtimeBridge.setThinkingEffort?.(local).catch(() => undefined)
      }
    }).catch(() => {
      /* 桥暂时读不到时，沿用本机已经记下的档位。 */
    })
    return () => { cancelled = true }
  }, [])

  const choose = async (next: ThinkingPreference) => {
    chosen.current = true
    const previous = effort
    setFailed(false)
    setPending(true)
    setEffort(next)
    if (!saveThinkingPreference(next)) {
      setEffort(previous)
      setFailed(true)
      setPending(false)
      return
    }
    try {
      const saved = await runtimeBridge.setThinkingEffort?.(next)
      if (saved && saved.effort !== next) throw new Error('Preference not confirmed')
    } catch {
      saveThinkingPreference(previous)
      setEffort(previous)
      setFailed(true)
    } finally {
      setPending(false)
    }
  }

  return (
    <section className="settings-section" aria-labelledby="thinking-effort-settings">
      <div className="section-title">
        <span className="section-icon"><Brain size={19} /></span>
        <div>
          <h2 id="thinking-effort-settings">{t('思考强度')}</h2>
          <p>{t('默认自动平衡速度与用量，也可以选固定强度。')}</p>
        </div>
      </div>
      <div className="thinking-effort-options" role="radiogroup" aria-label={t('思考强度')}>
        {LEVELS.map(level => (
          <button
            key={level.id}
            type="button"
            role="radio"
            aria-checked={effort === level.id}
            disabled={pending}
            className={effort === level.id ? 'is-selected' : ''}
            onClick={() => { void choose(level.id) }}
          >
            <strong>{t(level.label)}</strong>
            <small>{t(level.hint)}</small>
          </button>
        ))}
      </div>
      {failed && <p className="field-help" role="alert">{t('无法保存思考强度，请重试。')}</p>}
    </section>
  )
}
