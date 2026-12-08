import { Brain } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import {
  type ThinkingEffort,
  explicitThinkingEffort,
  parseThinkingEffort,
  readThinkingEffort,
  saveThinkingEffort,
} from '../chat/thinkingIntensity'
import { t } from '../i18n'
import { runtimeBridge } from '../platform/native'

const LEVELS: ReadonlyArray<{ id: ThinkingEffort; label: string; hint: string }> = [
  { id: 'none', label: '关闭思考', hint: '不进行思考，直接回答' },
  { id: 'low', label: '低强度', hint: '简短想一下再回答' },
  { id: 'high', label: '高强度', hint: '认真思考，这是当前默认' },
  { id: 'max', label: '最强思考', hint: '把思考拉到上限，回答更慢' },
]

/**
 * 设置里的思考强度。中文是界面原文；英文走 `t()`。
 * 本机 localStorage 与原生偏好一起写，对话请求和后台任务读的是同一档。
 */
export function ThinkingIntensitySettings() {
  const [effort, setEffort] = useState<ThinkingEffort>(() => readThinkingEffort())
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
        saveThinkingEffort(parsed)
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

  const choose = async (next: ThinkingEffort) => {
    chosen.current = true
    const previous = effort
    setFailed(false)
    setPending(true)
    setEffort(next)
    if (!saveThinkingEffort(next)) {
      setEffort(previous)
      setFailed(true)
      setPending(false)
      return
    }
    try {
      const saved = await runtimeBridge.setThinkingEffort?.(next)
      const parsed = parseThinkingEffort(saved?.effort)
      if (parsed) {
        saveThinkingEffort(parsed)
        setEffort(parsed)
      }
    } catch {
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
          <p>{t('决定回答前想多久。默认是高强度，和现在的主对话一样。DeepSeek 没有单独的中档，中等会按高处理。')}</p>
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
