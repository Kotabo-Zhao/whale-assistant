import { useEffect, useState } from 'react'
import { NameForm } from './DayActions'
import { useLanguage } from '../i18n'
import type { RuntimeBridge } from '../platform/types'
import { Sheet } from './Sheet'
import { nicknameKey, readName } from './nickname'

type Usage = { cache: number; background: number; compressed: number; cost: number; total: number }
const count = (n: unknown) => typeof n === 'number' && Number.isFinite(n) ? Math.max(0, n) : 0
const share = (n: unknown) => Math.round(Math.min(1, count(n)) * 100)

function UsageDetails({ bridge }: { bridge: RuntimeBridge }) {
  const en = useLanguage() === 'en'
  const [usage, setUsage] = useState<Usage | null>()
  useEffect(() => {
    let alive = true
    const load = async () => {
      const reply = await bridge.companionDashboard({ operation: 'usageSummary' })
      if (!alive) return
      setUsage({
        cache: share(reply.chatCacheHitRatio ?? reply.cacheHitRatio),
        background: share(reply.backgroundCacheHitRatio),
        compressed: share(reply.compressionRatio),
        cost: count(reply.estimatedYuan),
        total: [reply.chatTokens, reply.workerTokens, reply.bgTokens, reply.phoneTokens, reply.petTokens]
          .reduce<number>((sum, value) => sum + count(value), 0) || count(reply.totalTokens),
      })
    }
    void load().catch(() => { if (alive) setUsage(null) })
    return () => { alive = false }
  }, [bridge])
  if (usage === undefined) return <p role="status">{en ? 'Loading…' : '正在读取…'}</p>
  if (usage === null) return <p>{en ? 'Usage is unavailable' : '暂时无法获取用量'}</p>
  return <dl className="tide-usage">
    <dt>{en ? 'Estimated spend' : '预估费用'}</dt><dd>¥{usage.cost.toFixed(4)}</dd>
    <dt>{en ? 'Tokens used' : '总用量'}</dt><dd>{usage.total.toLocaleString()} tokens</dd>
    <dt>{en ? 'Chat cache hits' : '对话缓存命中'}</dt><dd>{usage.cache}%</dd>
    <dt>{en ? 'Background cache hits' : '后台缓存命中'}</dt><dd>{usage.background}%</dd>
    <dt>{en ? 'Compression' : '压缩率'}</dt><dd>{usage.compressed}%</dd>
  </dl>
}

export function ChatDetails({ bridge, close, onName }: { bridge: RuntimeBridge; close: () => void; onName: (name: string) => void }) {
  const en = useLanguage() === 'en'
  const [mood, setMood] = useState('')
  const [error, setError] = useState('')
  const [showUsage, setShowUsage] = useState(false)
  useEffect(() => {
    let alive = true
    const load = async () => {
      const reply = await bridge.companionDashboard({ operation: 'personaEmotionActive' })
      const emotion = reply?.emotion as { moodLabel?: string; bondLevel?: number } | undefined
      if (alive && typeof emotion?.moodLabel === 'string') setMood(emotion.moodLabel)
    }
    void load().catch(() => undefined)
    return () => { alive = false }
  }, [bridge])
  return <Sheet title={en ? 'About Whale' : '关于小鲸'} onClose={close} manageBack={false}>
    {mood && <p>{mood}</p>}
    <NameForm value={readName()} save={name => {
      try {
        if (name) localStorage.setItem(nicknameKey, name)
        else localStorage.removeItem(nicknameKey)
        onName(name)
        close()
      } catch { setError(en ? 'Could not save name' : '未能保存称呼') }
    }}/>
    {error && <p role="alert">{error}</p>}
    <details className="tide-usage-details" onToggle={event => setShowUsage(event.currentTarget.open)}>
      <summary>{en ? 'Usage and cost' : '用量与费用'}</summary>
      {showUsage && <UsageDetails bridge={bridge}/>}
    </details>
  </Sheet>
}
