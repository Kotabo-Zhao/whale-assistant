import { useEffect, useState } from 'react'
import { runtimeBridge } from '../platform/native'
import { visibleWorkerStep } from '../chat/workingStatus'
import { t } from '../i18n'

const text = (value: unknown) => typeof value === 'string' ? value : ''
type Row = { id: string; title: string; status: string; step: string }

export function WorkerLedger() {
  const [items, setItems] = useState<Row[]>()
  const [error, setError] = useState('')
  const [refresh, setRefresh] = useState(0)
  const [filter, setFilter] = useState('')
  useEffect(() => {
    let disposed = false
    let timer: number | undefined
    async function reload() {
      try {
        if (document.hidden) return
        const result = await runtimeBridge.companionDashboard?.({ operation: 'workerList' })
        const rows: unknown = result?.workers ?? result?.items
        if (!Array.isArray(rows)) throw new Error()
        if (disposed) return
        setError('')
        setItems((rows as Record<string, unknown>[]).flatMap(w => typeof w?.id === 'string' ? [{
          id: w.id, title: text(w.title || w.task || t('后台任务')),
          status: text(w.status || w.state || 'unknown'),
          step: visibleWorkerStep(text(w.attention || w.currentStep || w.progress || '')),
        }] : []))
      } catch { if (!disposed) setError(t('暂时无法读取后台任务')) }
      finally { if (!disposed) timer = window.setTimeout(() => { void reload() }, 6000) }
    }
    void reload()
    return () => { disposed = true; clearTimeout(timer) }
  }, [refresh])
  const labels: Record<string, string> = {
    running: t('执行中'), queued: t('排队中'), completed: t('已完成'), done: t('已完成'),
    failed: t('失败'), cancelled: t('已取消'), blocked: t('等待处理'), needs_input: t('等待处理'), attention: t('等待处理'),
  }
  const selected = items?.filter(w => !filter || labels[w.status] === filter)
  return <div className="assistant-task-list">
    <div className="chat-controls">
      <select aria-label={t('任务状态')} value={filter} onChange={event => setFilter(event.target.value)}>
        <option value="">{t('全部')}</option>
        {[...new Set(Object.values(labels))].map(value => <option key={value}>{value}</option>)}
      </select>
      <button onClick={() => setRefresh(n => n + 1)}>{t('刷新')}</button>
    </div>
    {error && <p role="alert">{error}</p>}
    {!error && !selected?.length && <p>{items ? t('暂无匹配任务') : t('加载中')}</p>}
    {selected?.map(w => <article className="assistant-task-card" key={w.id}>
      <div><strong>{w.title}</strong><small>{labels[w.status] ?? w.status} · {w.id}</small><small>{w.step}</small></div>
      {['running','queued','blocked','needs_input','attention'].includes(w.status) &&
        <button onClick={() => {
          if (!window.confirm(t('停止这个后台任务？'))) return
          void runtimeBridge.whaleNativeChatCancel?.({ requestId: '', taskId: w.id }).then(res => {
            if (res.ok) setRefresh(n => n+1)
            else setError(t('停止未确认'))
          }).catch(() => setError(t('停止未确认')))
        }}>{t('停止')}</button>}
    </article>)}
  </div>
}
