import { useCallback, useEffect, useState } from 'react'
import { runtimeBridge } from '../platform/native'
import './MemoryDiaryPanel.css'

interface DiaryEntry {
  date: string
  title: string
  summary: string
  highlights: string[]
  mood: string
  memoryCount: number
  updatedAtMs: number
}

function parseEntries(raw: unknown): DiaryEntry[] {
  if (!raw || typeof raw !== 'object') return []
  const o = raw as Record<string, unknown>
  if (!Array.isArray(o.entries)) return []
  return o.entries
    .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
    .map(item => ({
      date: typeof item.date === 'string' ? item.date : '',
      title: typeof item.title === 'string' ? item.title : '',
      summary: typeof item.summary === 'string' ? item.summary : '',
      highlights: Array.isArray(item.highlights)
        ? item.highlights.filter((h): h is string => typeof h === 'string' && h.trim().length > 0)
        : [],
      mood: typeof item.mood === 'string' && item.mood.trim() ? item.mood : '温暖陪伴',
      memoryCount: typeof item.memoryCount === 'number' ? item.memoryCount : 0,
      updatedAtMs: typeof item.updatedAtMs === 'number' ? item.updatedAtMs : 0,
    }))
    .filter(e => e.date.length > 0)
}

function formatDiaryDate(dateStr: string): { day: string; ym: string } {
  const parts = dateStr.split('-')
  if (parts.length === 3) {
    return { day: parts[2], ym: `${parts[0]}.${parts[1]}` }
  }
  return { day: dateStr, ym: '' }
}

export function MemoryDiaryPanel() {
  const [entries, setEntries] = useState<DiaryEntry[]>([])
  const [loading, setLoading] = useState(true)
  const [refreshing, setRefreshing] = useState(false)

  const load = useCallback(async (forceRefresh = false) => {
    if (!runtimeBridge.companionDashboard) {
      setLoading(false)
      return
    }
    if (forceRefresh) setRefreshing(true)
    else setLoading(true)
    try {
      const res = await runtimeBridge.companionDashboard({
        operation: forceRefresh ? 'memoryDiaryRefresh' : 'memoryDiaryList',
      })
      setEntries(parseEntries(res))
    } finally {
      setLoading(false)
      setRefreshing(false)
    }
  }, [])

  useEffect(() => {
    void load(false)
  }, [load])

  return (
    <section className="md-panel" aria-label="每日鲸鱼日记">
      <div className="md-head">
        <div>
          <strong className="md-title">鲸鱼日记</strong>
          <small className="md-sub">每天在本地悄悄记下陪你聊过的事，不上传云端</small>
        </div>
        <button
          type="button"
          className="md-refresh-btn"
          disabled={refreshing}
          onClick={() => { void load(true) }}
        >
          {refreshing ? '整理中…' : '更新今日'}
        </button>
      </div>

      {loading ? (
        <div className="md-empty">正在翻开日记本…</div>
      ) : entries.length === 0 ? (
        <div className="md-empty">
          <strong>还没有日记记录</strong>
          <p>今天和鲸鱼聊几句，或点右上角「更新今日」，就会生成第一篇本地日记。</p>
        </div>
      ) : (
        <div className="md-timeline">
          {entries.map((entry, idx) => {
            const { day, ym } = formatDiaryDate(entry.date)
            return (
              <article className={`md-card${idx === 0 ? ' is-today' : ''}`} key={entry.date}>
                <div className="md-card-top">
                  <div className="md-date-badge">
                    <span className="md-day">{day}</span>
                    {ym && <span className="md-ym">{ym}</span>}
                  </div>
                  <div className="md-meta-right">
                    <span className="md-mood-pill">{entry.mood}</span>
                    {idx === 0 && <span className="md-today-tag">今天</span>}
                  </div>
                </div>
                <h4 className="md-entry-title">{entry.title}</h4>
                <p className="md-entry-summary">{entry.summary}</p>
                {entry.highlights.length > 0 && (
                  <div className="md-highlights">
                    {entry.highlights.map((hl, hIdx) => (
                      <span className="md-hl-chip" key={`${entry.date}-${hIdx}`}>{hl}</span>
                    ))}
                  </div>
                )}
              </article>
            )
          })}
        </div>
      )}
    </section>
  )
}
