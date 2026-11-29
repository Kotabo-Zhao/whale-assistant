import { useCallback, useEffect, useState } from 'react'
import { runtimeBridge } from '../platform/native'
import './MemoryDreamingPanel.css'

interface DreamConflict {
  olderId: string
  newerId: string
  olderText: string
  newerText: string
  sharedTopic: string
  reason: string
}

interface DreamStale {
  id: string
  text: string
  ageDays: number
  reason: string
}

interface TopicWikiPage {
  slug: string
  title: string
  category: string
  summary: string
  markdown: string
  tags?: string[]
  sourceCount: number
  verifiedCount: number
  updatedAtMs: number
}

interface DreamStatus {
  autoDreamEnabled: boolean
  lastRunAtMs: number
  lastTrigger: string
  activeCount: number
  verifiedCount: number
  mergedDuplicatesCount: number
  promotedVerifiedCount: number
  wikiCount: number
  conflicts: DreamConflict[]
  staleItems: DreamStale[]
  wikis: TopicWikiPage[]
}

function parseDreamStatus(raw: unknown): DreamStatus | null {
  if (!raw || typeof raw !== 'object') return null
  const o = raw as Record<string, unknown>
  if (o.ok !== true && !Array.isArray(o.wikis) && typeof o.autoDreamEnabled !== 'boolean') return null
  return {
    autoDreamEnabled: o.autoDreamEnabled !== false,
    lastRunAtMs: typeof o.lastRunAtMs === 'number' ? o.lastRunAtMs : 0,
    lastTrigger: typeof o.lastTrigger === 'string' ? o.lastTrigger : '',
    activeCount: typeof o.activeCount === 'number' ? o.activeCount : 0,
    verifiedCount: typeof o.verifiedCount === 'number' ? o.verifiedCount : 0,
    mergedDuplicatesCount: typeof o.mergedDuplicatesCount === 'number' ? o.mergedDuplicatesCount : 0,
    promotedVerifiedCount: typeof o.promotedVerifiedCount === 'number' ? o.promotedVerifiedCount : 0,
    wikiCount: typeof o.wikiCount === 'number' ? o.wikiCount : 0,
    conflicts: Array.isArray(o.conflicts) ? (o.conflicts as DreamConflict[]) : [],
    staleItems: Array.isArray(o.staleItems) ? (o.staleItems as DreamStale[]) : [],
    wikis: Array.isArray(o.wikis) ? (o.wikis as TopicWikiPage[]) : [],
  }
}

export function MemoryDreamingPanel({ onMutated }: { onMutated?: () => void }) {
  const [status, setStatus] = useState<DreamStatus | null>(null)
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState('')
  const [expandedWiki, setExpandedWiki] = useState<string | null>(null)

  const loadStatus = useCallback(async () => {
    if (!runtimeBridge.companionDashboard) return
    try {
      const res = await runtimeBridge.companionDashboard({ operation: 'memoryDreamStatus' })
      const parsed = parseDreamStatus(res)
      if (parsed) setStatus(parsed)
    } catch {
      // Ignore in unsupported web-only preview
    }
  }, [])

  useEffect(() => {
    void loadStatus()
  }, [loadStatus])

  const runDreamingNow = async () => {
    if (!runtimeBridge.companionDashboard || busy) return
    setBusy(true)
    setNotice('')
    try {
      await runtimeBridge.companionDashboard({ operation: 'memoryDreamRun' })
      const fresh = await runtimeBridge.companionDashboard({ operation: 'memoryDreamStatus' })
      const parsed = parseDreamStatus(fresh)
      if (parsed) {
        setStatus(parsed)
        setNotice(`整理完成：合并 ${parsed.mergedDuplicatesCount} 条重复，晋升 ${parsed.promotedVerifiedCount} 条已验证规则，更新 ${parsed.wikiCount} 篇主题百科。`)
      }
      onMutated?.()
    } catch {
      setNotice('本次记忆整理未能完成，请稍后重试。')
    } finally {
      setBusy(false)
    }
  }

  const toggleAutoDream = async (enabled: boolean) => {
    if (!runtimeBridge.companionDashboard || busy) return
    setBusy(true)
    try {
      const res = await runtimeBridge.companionDashboard({ operation: 'memoryDreamConfig', enabled })
      const parsed = parseDreamStatus(res)
      if (parsed) setStatus(parsed)
    } finally {
      setBusy(false)
    }
  }

  const resolveIssue = async (action: 'supersede' | 'verify' | 'refute', targetId: string, replacementId = '') => {
    if (!runtimeBridge.companionDashboard || busy) return
    setBusy(true)
    try {
      await runtimeBridge.companionDashboard({
        operation: 'memoryDreamResolve',
        action,
        targetId,
        replacementId,
      })
      const fresh = await runtimeBridge.companionDashboard({ operation: 'memoryDreamStatus' })
      const parsed = parseDreamStatus(fresh)
      if (parsed) setStatus(parsed)
      onMutated?.()
    } finally {
      setBusy(false)
    }
  }

  const deleteWiki = async (slug: string) => {
    if (!runtimeBridge.companionDashboard || busy) return
    setBusy(true)
    try {
      await runtimeBridge.companionDashboard({ operation: 'memoryWikiDelete', slug })
      await loadStatus()
    } finally {
      setBusy(false)
    }
  }

  if (!status) return null

  const issueCount = status.conflicts.length + status.staleItems.length

  return (
    <section className="dream-panel" aria-label="离线做梦记忆体检与主题百科">
      <div className="dream-head">
        <div className="dream-head-copy">
          <strong>记忆做梦整理与主题百科</strong>
          <small>
            {status.lastRunAtMs > 0
              ? `上次整理：${new Date(status.lastRunAtMs).toLocaleString()}`
              : '充电空闲时自动回读对话纠偏、去重并生成主题百科'}
          </small>
        </div>
        <button
          type="button"
          className="button button-primary dream-run-btn"
          disabled={busy}
          onClick={() => { void runDreamingNow() }}
        >
          {busy ? '整理中…' : '立即做梦整理'}
        </button>
      </div>

      <div className="dream-metrics">
        <div className="dream-metric">
          <strong>{status.activeCount}</strong>
          <span>有效记忆</span>
        </div>
        <div className="dream-metric">
          <strong>{status.verifiedCount}</strong>
          <span>已验证规则</span>
        </div>
        <div className="dream-metric">
          <strong>{status.wikiCount}</strong>
          <span>主题百科</span>
        </div>
        <div className="dream-metric">
          <strong className={issueCount > 0 ? 'is-warn' : ''}>{issueCount}</strong>
          <span>待体检项</span>
        </div>
      </div>

      <label className="dream-toggle-row">
        <span>
          <strong>夜间充电自动做梦整理</strong>
          <small>仅在手机充电且息屏空闲时每日运行 1 次</small>
        </span>
        <input
          type="checkbox"
          role="switch"
          checked={status.autoDreamEnabled}
          disabled={busy}
          onChange={e => { void toggleAutoDream(e.target.checked) }}
        />
      </label>

      {notice && <p className="dream-notice" role="status">{notice}</p>}

      {status.conflicts.length > 0 && (
        <details className="dream-disclosure" open>
          <summary><strong>发现潜在冲突（{status.conflicts.length}）</strong></summary>
          <div className="dream-issue-list">
            {status.conflicts.map(c => (
              <div className="dream-issue-card" key={`${c.olderId}-${c.newerId}`}>
                <div className="dream-issue-topic">主题「{c.sharedTopic}」· {c.reason}</div>
                <div className="dream-diff-row"><span className="dream-tag is-old">旧</span><span>{c.olderText}</span></div>
                <div className="dream-diff-row"><span className="dream-tag is-new">新</span><span>{c.newerText}</span></div>
                <div className="dream-issue-actions">
                  <button type="button" disabled={busy} onClick={() => { void resolveIssue('supersede', c.olderId, c.newerId) }}>
                    保留较新并替代旧条
                  </button>
                </div>
              </div>
            ))}
          </div>
        </details>
      )}

      {status.staleItems.length > 0 && (
        <details className="dream-disclosure">
          <summary><strong>陈旧低权重条目（{status.staleItems.length}）</strong></summary>
          <div className="dream-issue-list">
            {status.staleItems.map(item => (
              <div className="dream-issue-card" key={item.id}>
                <div className="dream-issue-topic">{item.reason}</div>
                <div className="dream-stale-text">{item.text}</div>
                <div className="dream-issue-actions">
                  <button type="button" disabled={busy} onClick={() => { void resolveIssue('verify', item.id) }}>保留并标为已验证</button>
                  <button type="button" className="button-danger-quiet" disabled={busy} onClick={() => { void resolveIssue('refute', item.id) }}>移出召回</button>
                </div>
              </div>
            ))}
          </div>
        </details>
      )}

      {status.wikis.length > 0 && (
        <details className="dream-disclosure">
          <summary><strong>个人主题百科（{status.wikis.length} 篇）</strong></summary>
          <div className="dream-wiki-list">
            {status.wikis.map(w => {
              const opened = expandedWiki === w.slug
              return (
                <article className="dream-wiki-card" key={w.slug}>
                  <div className="dream-wiki-top" onClick={() => setExpandedWiki(opened ? null : w.slug)}>
                    <div>
                      <strong>{w.title}</strong>
                      <small>{w.sourceCount} 条记忆 · {w.verifiedCount} 条已验证</small>
                    </div>
                    <span className="dream-wiki-toggle">{opened ? '收起' : '展开'}</span>
                  </div>
                  <p className="dream-wiki-summary">{w.summary}</p>
                  {opened && (
                    <div className="dream-wiki-body">
                      <pre>{w.markdown}</pre>
                      <button type="button" className="button-danger-quiet" disabled={busy} onClick={() => { void deleteWiki(w.slug) }}>
                        删除此百科页
                      </button>
                    </div>
                  )}
                </article>
              )
            })}
          </div>
        </details>
      )}
    </section>
  )
}
