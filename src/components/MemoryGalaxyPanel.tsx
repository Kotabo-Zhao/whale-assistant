import { useCallback, useEffect, useMemo, useState } from 'react'
import type { CompanionRow } from '../platform/companion'
import { runtimeBridge } from '../platform/native'
import './MemoryGalaxyPanel.css'

type DomainKey = 'profile' | 'preference' | 'project' | 'people' | 'routine' | 'constraint'

interface DreamConflict {
  olderId: string
  newerId: string
  olderText: string
  newerText: string
  sharedTopic: string
  reason: string
}

export interface MemoryGalaxyPanelProps {
  rows: CompanionRow[]
  onEdit?: (row: CompanionRow) => void
  onTogglePin?: (row: CompanionRow) => void
  onDelete?: (row: CompanionRow) => void
  onMutated?: () => void
}

interface DomainMeta {
  key: DomainKey
  short: string
  title: string
  desc: string
  colorVar: string
  gradId: string
}

const DOMAIN_LIST: DomainMeta[] = [
  { key: 'project', short: '工作', title: '工作与目标', desc: '关于你的专业方向与推进中的事', colorVar: 'var(--mg-c-project)', gradId: 'mg_orb_project' },
  { key: 'routine', short: '作息', title: '作息与日程', desc: '你的生活节奏与日常习惯', colorVar: 'var(--mg-c-routine)', gradId: 'mg_orb_routine' },
  { key: 'preference', short: '偏好', title: '饮食与偏好', desc: '你喜欢的口味、风格与小习惯', colorVar: 'var(--mg-c-preference)', gradId: 'mg_orb_preference' },
  { key: 'people', short: '人际', title: '重要人际', desc: '家人、朋友与常联系的伙伴', colorVar: 'var(--mg-c-people)', gradId: 'mg_orb_people' },
  { key: 'profile', short: '画像', title: '关于我', desc: '鲸鱼记住的你的背景与特点', colorVar: 'var(--mg-c-profile)', gradId: 'mg_orb_profile' },
  { key: 'constraint', short: '约定', title: '沟通约定', desc: '你希望鲸鱼始终牢记的偏好边界', colorVar: 'var(--mg-c-constraint)', gradId: 'mg_orb_constraint' },
]

const DOMAIN_MAP: Record<DomainKey, DomainMeta> = Object.fromEntries(
  DOMAIN_LIST.map(d => [d.key, d]),
) as Record<DomainKey, DomainMeta>

function inferDomain(row: CompanionRow): DomainKey {
  const explicitSource = (row as Record<string, unknown>).categorySource === 'explicit'
  const raw = typeof row.category === 'string' ? row.category.toLowerCase().trim() : ''
  if (explicitSource && (raw === 'profile' || raw === 'preference' || raw === 'project' || raw === 'people' || raw === 'routine' || raw === 'constraint')) {
    return raw
  }
  const t = (row.text || '').trim().toLowerCase()
  if (!t) return 'profile'
  if (/忌口|过敏|免打扰|底线|禁止|绝不|不要给我|别给我|不要推|绝对不要|保密|隐私边界/.test(t)) {
    return 'constraint'
  }
  const rules: Array<[DomainKey, string[], number]> = [
    ['constraint', ['不要', '别用', '务必', '规则', '边界', '提醒我别', '只用', '必须'], 1],
    ['project', ['项目', '开发', '面试', '考试', '研究', '方案', '需求', '重构', '上线', '论文', '频道', '计划', '目标', '架构', '代码', '汇报'], 2],
    ['people', ['同事', '老板', '导师', '朋友', '家人', '父母', '妈妈', '爸爸', '伴侣', '老婆', '老公', '女友', '男友', '女儿', '儿子', '客户', '团队', '同学'], 2],
    ['routine', ['每周', '每天', '例会', '早起', '熬夜', '睡觉', '起床', '睡眠', '通勤', '作息', '健身', '跑步', '运动', '日程', '打卡', '午休', '周末'], 2],
    ['preference', ['喜欢', '讨厌', '偏好', '习惯', '爱吃', '爱喝', '奶茶', '咖啡', '美式', '控糖', '清淡', '风格', '语气', '简洁', '直接', '主题', '审美', '称呼'], 2],
    ['profile', ['我是', '我叫', '职业', '工程师', '住在', '来自', '毕业', '学校', '公司', '背景', '擅长', '工作是', '专业'], 2],
  ]
  let bestKey: DomainKey | null = null
  let bestScore = 0
  for (const [key, cues, weight] of rules) {
    let hits = 0
    for (const cue of cues) {
      if (t.includes(cue)) hits++
    }
    const score = hits * weight
    if (score > bestScore) {
      bestScore = score
      bestKey = key
    }
  }
  if (bestKey) return bestKey
  if (raw === 'profile' || raw === 'preference' || raw === 'project' || raw === 'people' || raw === 'routine' || raw === 'constraint') {
    return raw
  }
  return t.startsWith('我是') || t.startsWith('我在') || t.startsWith('我叫') ? 'profile' : 'preference'
}

function shortLabel(text: string): string {
  const cleaned = text.replace(/\s+/g, ' ').replace(/^[「【(（]+/, '').trim()
  if (cleaned.length <= 7) return cleaned
  const firstClause = cleaned.split(/[，。！？；,:：]/)[0]?.trim() || cleaned
  if (firstClause.length >= 3 && firstClause.length <= 8) return firstClause
  return `${cleaned.slice(0, 6)}…`
}

function formatMemoryTime(ts: unknown): string {
  if (typeof ts !== 'number' || !Number.isFinite(ts) || ts <= 0) return '已记住'
  const diffDays = Math.floor((Date.now() - ts) / 86400000)
  if (diffDays <= 0) return '今天记住'
  if (diffDays === 1) return '昨天记住'
  if (diffDays < 30) return `${diffDays} 天前记住`
  return new Date(ts).toLocaleDateString()
}

function fourStarPath(cx: number, cy: number, R: number): string {
  return `M ${cx} ${cy - R} Q ${cx} ${cy} ${cx + R} ${cy} Q ${cx} ${cy} ${cx} ${cy + R} Q ${cx} ${cy} ${cx - R} ${cy} Q ${cx} ${cy} ${cx} ${cy - R} Z`
}

function DomainIcon({ domain, size = 18 }: { domain: DomainKey; size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      {domain === 'project' && (
        <>
          <rect x="6" y="6" width="12" height="12" rx="3" fill="currentColor" fillOpacity="0.16" />
          <rect x="9.5" y="9.5" width="5" height="5" rx="1" />
          <path d="M9 2.5v3M15 2.5v3M9 18.5v3M15 18.5v3M2.5 9h3M2.5 15h3M18.5 9h3M18.5 15h3" />
        </>
      )}
      {domain === 'routine' && (
        <>
          <path d="M19.5 14.2A7.5 7.5 0 0 1 9.8 4.5a7.5 7.5 0 1 0 9.7 9.7Z" fill="currentColor" fillOpacity="0.18" />
          <path d="M16.5 4.5v3M15 6h3" strokeWidth="1.5" />
        </>
      )}
      {domain === 'preference' && (
        <>
          <path d="M5 10h11v4.5a4.5 4.5 0 0 1-4.5 4.5h-2A4.5 4.5 0 0 1 5 14.5V10Z" fill="currentColor" fillOpacity="0.18" />
          <path d="M16 11h1.8a2.2 2.2 0 0 1 0 4.4H16" />
          <path d="M8.5 6.5c0-1 .8-1.5.8-2.5M12.5 6.5c0-1 .8-1.5.8-2.5" />
        </>
      )}
      {domain === 'people' && (
        <>
          <circle cx="9.5" cy="8.5" r="3" fill="currentColor" fillOpacity="0.18" />
          <path d="M4 19a5.5 5.5 0 0 1 11 0" />
          <circle cx="16.8" cy="9.5" r="2.2" />
          <path d="M16.5 14.5a4 4 0 0 1 3.8 4.2" />
        </>
      )}
      {domain === 'constraint' && (
        <>
          <path d="M12 3l7 3v5.5c0 4.5-3 7.8-7 9.5-4-1.7-7-5-7-9.5V6l7-3Z" fill="currentColor" fillOpacity="0.16" />
          <path d="M9.2 12.2l2 2 3.8-4" />
        </>
      )}
      {domain === 'profile' && (
        <>
          <path d="M12 3l2.2 6.8L21 12l-6.8 2.2L12 21l-2.2-6.8L3 12l6.8-2.2L12 3Z" fill="currentColor" fillOpacity="0.2" />
          <circle cx="18.5" cy="5.5" r="1.2" fill="currentColor" stroke="none" />
        </>
      )}
    </svg>
  )
}

function DomainSvgGlyph({ domain }: { domain: DomainKey }) {
  if (domain === 'project') {
    return (
      <g fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
        <rect x="6" y="6" width="12" height="12" rx="3" fill="currentColor" fillOpacity="0.16" />
        <rect x="9.5" y="9.5" width="5" height="5" rx="1" />
        <path d="M9 2.5v3M15 2.5v3M9 18.5v3M15 18.5v3M2.5 9h3M2.5 15h3M18.5 9h3M18.5 15h3" />
      </g>
    )
  }
  if (domain === 'routine') {
    return (
      <g fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
        <path d="M19.5 14.2A7.5 7.5 0 0 1 9.8 4.5a7.5 7.5 0 1 0 9.7 9.7Z" fill="currentColor" fillOpacity="0.18" />
        <path d="M16.5 4.5v3M15 6h3" strokeWidth="1.5" />
      </g>
    )
  }
  if (domain === 'preference') {
    return (
      <g fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
        <path d="M5 10h11v4.5a4.5 4.5 0 0 1-4.5 4.5h-2A4.5 4.5 0 0 1 5 14.5V10Z" fill="currentColor" fillOpacity="0.18" />
        <path d="M16 11h1.8a2.2 2.2 0 0 1 0 4.4H16" />
        <path d="M8.5 6.5c0-1 .8-1.5.8-2.5M12.5 6.5c0-1 .8-1.5.8-2.5" />
      </g>
    )
  }
  if (domain === 'people') {
    return (
      <g fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
        <circle cx="9.5" cy="8.5" r="3" fill="currentColor" fillOpacity="0.18" />
        <path d="M4 19a5.5 5.5 0 0 1 11 0" />
        <circle cx="16.8" cy="9.5" r="2.2" />
        <path d="M16.5 14.5a4 4 0 0 1 3.8 4.2" />
      </g>
    )
  }
  if (domain === 'constraint') {
    return (
      <g fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
        <path d="M12 3l7 3v5.5c0 4.5-3 7.8-7 9.5-4-1.7-7-5-7-9.5V6l7-3Z" fill="currentColor" fillOpacity="0.16" />
        <path d="M9.2 12.2l2 2 3.8-4" />
      </g>
    )
  }
  return (
    <g fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
      <path d="M12 3l2.2 6.8L21 12l-6.8 2.2L12 21l-2.2-6.8L3 12l6.8-2.2L12 3Z" fill="currentColor" fillOpacity="0.2" />
      <circle cx="18.5" cy="5.5" r="1.2" fill="currentColor" stroke="none" />
    </g>
  )
}

export function MemoryGalaxyPanel({ rows, onEdit, onTogglePin, onDelete, onMutated }: MemoryGalaxyPanelProps) {
  const [filter, setFilter] = useState<'all' | 'conflict' | DomainKey>('all')
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [focusedCluster, setFocusedCluster] = useState<DomainKey | null>(null)
  const [conflicts, setConflicts] = useState<DreamConflict[]>([])
  const [resolving, setResolving] = useState(false)
  const [activeConflictIdx, setActiveConflictIdx] = useState(0)

  const loadConflicts = useCallback(async () => {
    if (!runtimeBridge.companionDashboard) return
    try {
      const res = await runtimeBridge.companionDashboard({ operation: 'memoryDreamStatus' }) as Record<string, unknown> | null
      if (res && Array.isArray(res.conflicts)) {
        setConflicts(res.conflicts as DreamConflict[])
      }
    } catch {
      // 忽略旧环境或离线状态
    }
  }, [])

  useEffect(() => {
    if (rows.length > 0) {
      void loadConflicts()
    }
  }, [loadConflicts, rows.length])

  const enriched = useMemo(() => {
    return rows.map(row => ({
      row,
      domain: inferDomain(row),
      short: shortLabel(row.text),
      timeLabel: formatMemoryTime(row.createdAt),
    }))
  }, [rows])

  const groupedByDomain = useMemo(() => {
    const map = new Map<DomainKey, typeof enriched>()
    for (const item of enriched) {
      const bucket = map.get(item.domain)
      if (bucket) bucket.push(item)
      else map.set(item.domain, [item])
    }
    return map
  }, [enriched])

  const activeDomains = useMemo(() => {
    return DOMAIN_LIST.filter(d => (groupedByDomain.get(d.key)?.length ?? 0) > 0)
  }, [groupedByDomain])

  const conflictIds = useMemo(() => {
    const set = new Set<string>()
    for (const c of conflicts) {
      set.add(c.olderId)
      set.add(c.newerId)
    }
    return set
  }, [conflicts])

  // 计算星图几何坐标（根据真实数据量动态均匀分布，最多同屏渲染 14 颗最核心的星点避免重叠）
  const layout = useMemo(() => {
    const cx = 170
    const cy = 168
    const hubR = activeDomains.length <= 2 ? 62 : 66
    const starR = 124

    const hubs = activeDomains.map((dom, idx) => {
      const angle = (-Math.PI / 2) + (idx * 2 * Math.PI) / Math.max(activeDomains.length, 1) - (activeDomains.length === 4 ? Math.PI / 4 : 0)
      return {
        domain: dom,
        angle,
        x: cx + Math.cos(angle) * hubR,
        y: cy + Math.sin(angle) * hubR,
        count: groupedByDomain.get(dom.key)?.length ?? 0,
      }
    })

    const maxPerDomain = activeDomains.length <= 2 ? 5 : activeDomains.length <= 4 ? 3 : 2
    const sectorHalf = (Math.PI / Math.max(activeDomains.length, 1)) * 0.72
    const stars: Array<{
      id: string
      row: CompanionRow
      domain: DomainKey
      short: string
      timeLabel: string
      hubX: number
      hubY: number
      x: number
      y: number
      pinned: boolean
      isConflict: boolean
    }> = []

    hubs.forEach(hub => {
      const list = groupedByDomain.get(hub.domain.key) ?? []
      // 置顶与冲突记忆优先展示在星图外环
      const sorted = [...list].sort((a, b) => {
        const aScore = (conflictIds.has(a.row.id) ? 4 : 0) + (a.row.pinned === true ? 2 : 0)
        const bScore = (conflictIds.has(b.row.id) ? 4 : 0) + (b.row.pinned === true ? 2 : 0)
        return bScore - aScore
      })
      const picked = sorted.slice(0, maxPerDomain)
      picked.forEach((item, i) => {
        const spread = picked.length === 1
          ? 0
          : -sectorHalf + (i / (picked.length - 1)) * (sectorHalf * 2)
        const ang = hub.angle + spread
        const rOffset = i % 2 === 0 ? starR : starR - 10
        stars.push({
          id: item.row.id,
          row: item.row,
          domain: item.domain,
          short: item.short,
          timeLabel: item.timeLabel,
          hubX: hub.x,
          hubY: hub.y,
          x: Math.max(42, Math.min(298, cx + Math.cos(ang) * rOffset)),
          y: Math.max(32, Math.min(306, cy + Math.sin(ang) * rOffset)),
          pinned: item.row.pinned === true,
          isConflict: conflictIds.has(item.row.id),
        })
      })
    })

    return { cx, cy, hubs, stars }
  }, [activeDomains, groupedByDomain, conflictIds])

  const selectedItem = useMemo(() => {
    if (selectedId) {
      const found = enriched.find(e => e.row.id === selectedId)
      if (found) return found
    }
    if (layout.stars.length > 0) {
      return enriched.find(e => e.row.id === layout.stars[0].id) ?? enriched[0] ?? null
    }
    return enriched[0] ?? null
  }, [enriched, layout.stars, selectedId])

  const astrolabeTicks = useMemo(() => {
    const ticks: Array<{ x1: number; y1: number; x2: number; y2: number; major: boolean }> = []
    for (let a = 0; a < 360; a += 15) {
      const rad = (a * Math.PI) / 180
      const major = a % 45 === 0
      const r1 = major ? 120 : 123
      const r2 = 128
      ticks.push({
        x1: 170 + Math.cos(rad) * r1,
        y1: 168 + Math.sin(rad) * r1,
        x2: 170 + Math.cos(rad) * r2,
        y2: 168 + Math.sin(rad) * r2,
        major,
      })
    }
    return ticks
  }, [])

  const resolveConflict = useCallback(async (c: DreamConflict, keep: 'newer' | 'older' | 'both') => {
    if (!runtimeBridge.companionDashboard || resolving) return
    setResolving(true)
    try {
      await runtimeBridge.companionDashboard({
        operation: 'memoryDreamResolve',
        action: keep === 'newer' ? 'supersede' : keep === 'older' ? 'supersede' : 'verify',
        targetId: keep === 'newer' ? c.olderId : c.newerId,
        replacementId: keep === 'newer' ? c.newerId : keep === 'older' ? c.olderId : '',
      })
      await loadConflicts()
      onMutated?.()
    } finally {
      setResolving(false)
    }
  }, [loadConflicts, onMutated, resolving])

  if (rows.length === 0) {
    return (
      <section className="mg-panel mg-empty" aria-label="记忆星图">
        <div className="mg-empty-orb"><DomainIcon domain="profile" size={24} /></div>
        <strong>你的记忆星图还是空的</strong>
        <p>和鲸鱼多聊几句，或在上方写下第一条记忆，你的专属星图就会慢慢点亮。</p>
      </section>
    )
  }

  const activeConflict = conflicts[activeConflictIdx] ?? conflicts[0] ?? null

  return (
    <section className="mg-panel" aria-label="记忆星图">
      <div className="mg-head">
        <div>
          <strong className="mg-title">我的记忆星图</strong>
          <small className="mg-sub">鲸鱼记住了关于你的 {rows.length} 件事 · 点击星球可展开主题</small>
        </div>
        {focusedCluster && (
          <button type="button" className="mg-back-btn" onClick={() => setFocusedCluster(null)}>
            返回全览
          </button>
        )}
      </div>

      {/* 主题筛选胶囊 */}
      <div className="mg-filter-row" role="group" aria-label="按主题筛选星图">
        <button
          type="button"
          className={`mg-chip${filter === 'all' && !focusedCluster ? ' is-active' : ''}`}
          onClick={() => { setFilter('all'); setFocusedCluster(null) }}
        >
          全部 ({rows.length})
        </button>
        {activeDomains.map(dom => (
          <button
            key={dom.key}
            type="button"
            className={`mg-chip${(filter === dom.key || focusedCluster === dom.key) ? ' is-active' : ''}`}
            onClick={() => { setFilter(dom.key); setFocusedCluster(null) }}
          >
            {dom.short} ({groupedByDomain.get(dom.key)?.length ?? 0})
          </button>
        ))}
        {conflicts.length > 0 && (
          <button
            type="button"
            className={`mg-chip mg-chip-alert${filter === 'conflict' ? ' is-active' : ''}`}
            onClick={() => { setFilter('conflict'); setFocusedCluster(null) }}
          >
            有变化 ({conflicts.length})
          </button>
        )}
      </div>

      {/* 视图 A：主题星团展开模式 */}
      {focusedCluster ? (() => {
        const meta = DOMAIN_MAP[focusedCluster]
        const list = groupedByDomain.get(focusedCluster) ?? []
        const top3 = list.slice(0, 3)
        const pts = top3.length === 1
          ? [{ x: 163, y: 34 }]
          : top3.length === 2
            ? [{ x: 92, y: 44 }, { x: 234, y: 36 }]
            : [{ x: 56, y: 48 }, { x: 163, y: 26 }, { x: 270, y: 46 }]
        const arcD = pts.length === 2
          ? `M ${pts[0].x} ${pts[0].y} Q 163 14, ${pts[1].x} ${pts[1].y}`
          : pts.length === 3
            ? `M ${pts[0].x} ${pts[0].y} Q 110 18, ${pts[1].x} ${pts[1].y} T ${pts[2].x} ${pts[2].y}`
            : ''

        return (
          <div className="mg-cluster-view">
            <div className="mg-cluster-hero">
              <div className="mg-cluster-hero-left">
                <span className="mg-hero-orb" style={{ color: meta.colorVar }}>
                  <DomainIcon domain={meta.key} size={20} />
                </span>
                <div>
                  <strong>{meta.title}</strong>
                  <small>{meta.desc}</small>
                </div>
              </div>
              <span className="mg-cluster-count" style={{ color: meta.colorVar }}>{list.length}</span>
            </div>

            {pts.length >= 2 && (
              <div className="mg-constellation-box">
                <svg className="mg-svg" viewBox="0 0 326 88" role="img" aria-label={`${meta.title}记忆星链`}>
                  <path d={arcD} fill="none" stroke={meta.colorVar} strokeWidth="5" opacity="0.14" strokeLinecap="round" />
                  <path d={arcD} fill="none" stroke={meta.colorVar} strokeWidth="1.5" className="mg-flow-arc" opacity="0.82" />
                  {pts.map((p, idx) => (
                    <g key={top3[idx].row.id}>
                      <circle cx={p.x} cy={p.y} r="13" fill={meta.colorVar} opacity="0.16" />
                      <path d={fourStarPath(p.x, p.y, 9.5)} fill="#ffffff" stroke={meta.colorVar} strokeWidth="1.3" />
                      <rect x={p.x - 36} y={p.y + 14} width="72" height="17" rx="8.5" className="mg-tag-bg" />
                      <text x={p.x} y={p.y + 25.5} textAnchor="middle" className="mg-tag-text">{top3[idx].short}</text>
                    </g>
                  ))}
                </svg>
              </div>
            )}

            <div className="mg-cluster-list">
              {list.map(item => (
                <article className="mg-mem-card" key={item.row.id}>
                  <div className="mg-mem-top">
                    <span className="mg-mem-badge" style={{ color: meta.colorVar }}>
                      <DomainIcon domain={meta.key} size={11} />
                      {item.row.pinned === true ? '置顶记住' : meta.short}
                    </span>
                    <span>{item.timeLabel}</span>
                  </div>
                  <p className="mg-mem-text">{item.row.text}</p>
                  <div className="mg-mem-actions">
                    {onTogglePin && (
                      <button type="button" onClick={() => onTogglePin(item.row)}>
                        {item.row.pinned === true ? '取消置顶' : '置顶'}
                      </button>
                    )}
                    {onEdit && (
                      <button type="button" onClick={() => onEdit(item.row)}>编辑</button>
                    )}
                    {onDelete && (
                      <button type="button" className="mg-btn-danger" onClick={() => onDelete(item.row)}>遗忘</button>
                    )}
                  </div>
                </article>
              ))}
            </div>
          </div>
        )
      })() : (
        <>
          {/* 视图 B：精密星仪记忆总览 */}
          <div className="mg-canvas-card">
            <svg className="mg-svg" viewBox="0 0 340 340" role="img" aria-label="交互式记忆星图">
              <defs>
                <filter id="mgStarGlow" x="-40%" y="-40%" width="180%" height="180%">
                  <feGaussianBlur stdDeviation="3.2" result="blur" />
                  <feMerge>
                    <feMergeNode in="blur" />
                    <feMergeNode in="SourceGraphic" />
                  </feMerge>
                </filter>
                <radialGradient id="mgCoreSphere" cx="35%" cy="28%" r="70%">
                  <stop offset="0%" stopColor="#ffffff" stopOpacity="0.95" />
                  <stop offset="30%" stopColor="var(--mg-accent)" stopOpacity="0.92" />
                  <stop offset="82%" stopColor="var(--mg-accent-2)" stopOpacity="0.95" />
                  <stop offset="100%" stopColor="#1e1b4b" stopOpacity="0.9" />
                </radialGradient>
                {DOMAIN_LIST.map(dom => (
                  <radialGradient key={dom.gradId} id={dom.gradId} cx="32%" cy="26%" r="72%">
                    <stop offset="0%" stopColor="#ffffff" stopOpacity="0.52" />
                    <stop offset="42%" stopColor={dom.colorVar} stopOpacity="0.28" />
                    <stop offset="100%" stopColor={dom.colorVar} stopOpacity="0.06" />
                  </radialGradient>
                ))}
              </defs>

              {/* 精密同心刻度环 */}
              <g className="mg-orbit-spin" opacity="0.82">
                <circle cx="170" cy="168" r="66" fill="none" stroke="var(--mg-orbit)" strokeWidth="1" strokeDasharray="2 4" />
                <circle cx="170" cy="168" r="126" fill="none" stroke="var(--mg-orbit)" strokeWidth="0.9" strokeDasharray="1 6" />
                {astrolabeTicks.map((tk, i) => (
                  <line key={i} x1={tk.x1} y1={tk.y1} x2={tk.x2} y2={tk.y2} stroke="var(--mg-orbit)" strokeWidth={tk.major ? 1.3 : 0.8} />
                ))}
              </g>

              {/* 中心 → 主题星球连线 */}
              {layout.hubs.map(hub => {
                const dim = filter !== 'all' && filter !== hub.domain.key
                const d = `M ${layout.cx} ${layout.cy} L ${hub.x} ${hub.y}`
                return (
                  <g key={`edge_${hub.domain.key}`} opacity={dim ? 0.14 : 0.55}>
                    <path d={d} stroke={hub.domain.colorVar} strokeWidth={dim ? 1 : 1.7} fill="none" />
                    {!dim && (
                      <circle r="1.9" fill={hub.domain.colorVar} filter="url(#mgStarGlow)">
                        <animateMotion dur="3.6s" repeatCount="indefinite" path={d} />
                      </circle>
                    )}
                  </g>
                )
              })}

              {/* 主题星球 → 具体记忆星点连线 */}
              {layout.stars.map(st => {
                const match = filter === 'all' || filter === st.domain || (filter === 'conflict' && st.isConflict)
                const isSel = selectedItem?.row.id === st.id
                const col = st.isConflict ? 'var(--mg-c-alert)' : DOMAIN_MAP[st.domain].colorVar
                const d = `M ${st.hubX} ${st.hubY} Q ${(st.hubX + st.x) / 2} ${(st.hubY + st.y) / 2 - 8}, ${st.x} ${st.y}`
                return (
                  <g key={`sedge_${st.id}`} opacity={match ? (isSel ? 0.92 : 0.36) : 0.08}>
                    <path d={d} stroke={col} strokeWidth={isSel ? 2 : 1.1} fill="none" />
                    {isSel && match && (
                      <circle r="2.2" fill="#ffffff" filter="url(#mgStarGlow)">
                        <animateMotion dur="1.8s" repeatCount="indefinite" path={d} />
                      </circle>
                    )}
                  </g>
                )
              })}

              {/* 冲突双星流光红弧 */}
              {conflicts.map(c => {
                const a = layout.stars.find(s => s.id === c.olderId)
                const b = layout.stars.find(s => s.id === c.newerId)
                if (!a || !b) return null
                const mx = (a.x + b.x) / 2
                const my = Math.min(a.y, b.y) - 22
                const d = `M ${a.x} ${a.y} Q ${mx} ${my}, ${b.x} ${b.y}`
                return (
                  <g key={`conf_${c.olderId}_${c.newerId}`}>
                    <path d={d} stroke="var(--mg-c-alert)" strokeWidth="1.8" className="mg-flow-arc" fill="none" filter="url(#mgStarGlow)" />
                    <rect x={mx - 19} y={my - 4} width="38" height="15" rx="7.5" className="mg-tag-bg" stroke="var(--mg-c-alert)" strokeWidth="1.1" />
                    <text x={mx} y={my + 6.5} textAnchor="middle" fontSize="8.2" fontWeight="800" fill="var(--mg-c-alert)">有变化</text>
                  </g>
                )
              })}

              {/* 中心精密星核：「我」 */}
              <g className="mg-node" onClick={() => { setFilter('all'); setFocusedCluster(null) }}>
                <circle className="mg-pulse-halo" cx={layout.cx} cy={layout.cy} r="27" fill="none" stroke="var(--mg-accent)" strokeWidth="1.2" />
                <circle cx={layout.cx} cy={layout.cy} r="26" fill="none" stroke="var(--mg-orbit)" strokeWidth="1" strokeDasharray="6 4" />
                <circle cx={layout.cx} cy={layout.cy} r="21" fill="url(#mgCoreSphere)" stroke="rgba(255,255,255,0.55)" strokeWidth="1.2" filter="url(#mgStarGlow)" />
                <path d="M158 156 A15 15 0 0 1 180 154" fill="none" stroke="rgba(255,255,255,0.65)" strokeWidth="1.7" strokeLinecap="round" />
                <text x={layout.cx} y={layout.cy + 4.5} textAnchor="middle" fontSize="12.5" fontWeight="900" fill="#ffffff">我</text>
              </g>

              {/* 内环：立体高光玻璃星球主题节点 */}
              {layout.hubs.map(hub => {
                const dim = filter !== 'all' && filter !== hub.domain.key
                return (
                  <g
                    key={`hub_${hub.domain.key}`}
                    className="mg-node"
                    opacity={dim ? 0.2 : 1}
                    onClick={() => setFocusedCluster(hub.domain.key)}
                  >
                    <circle cx={hub.x} cy={hub.y} r="19" className="mg-orb-base" stroke={hub.domain.colorVar} strokeWidth="1.3" />
                    <circle cx={hub.x} cy={hub.y} r="18" fill={`url(#${hub.domain.gradId})`} />
                    <path d={`M${hub.x - 9} ${hub.y - 11} A14 14 0 0 1 ${hub.x + 9} ${hub.y - 11}`} fill="none" stroke="rgba(255,255,255,0.45)" strokeWidth="1.2" strokeLinecap="round" />
                    <g transform={`translate(${hub.x - 10}, ${hub.y - 10}) scale(0.84)`} style={{ color: hub.domain.colorVar }}>
                      <DomainSvgGlyph domain={hub.domain.key} />
                    </g>
                    <text x={hub.x} y={hub.y + 29} textAnchor="middle" className="mg-hub-label">
                      {hub.domain.short}
                    </text>
                  </g>
                )
              })}

              {/* 外环：四芒星菱形光核 + 悬浮毛玻璃微签 */}
              {layout.stars.map(st => {
                const match = filter === 'all' || filter === st.domain || (filter === 'conflict' && st.isConflict)
                const isSel = selectedItem?.row.id === st.id
                const col = st.isConflict ? 'var(--mg-c-alert)' : DOMAIN_MAP[st.domain].colorVar
                const R = isSel ? 11 : (st.pinned ? 9.5 : 7.5)
                return (
                  <g
                    key={`star_${st.id}`}
                    className="mg-node"
                    opacity={match ? 1 : 0.14}
                    onClick={() => setSelectedId(st.id)}
                  >
                    {isSel && (
                      <circle className="mg-pulse-halo" cx={st.x} cy={st.y} r={R + 4} fill="none" stroke={col} strokeWidth="1.4" />
                    )}
                    <circle cx={st.x} cy={st.y} r={R * 0.72} fill={col} opacity="0.22" filter="url(#mgStarGlow)" />
                    <path d={fourStarPath(st.x, st.y, R)} fill={isSel ? '#ffffff' : col} stroke={col} strokeWidth="1.2" filter="url(#mgStarGlow)" />
                    <rect
                      x={st.x - 36}
                      y={st.y + R + 4}
                      width="72"
                      height="17"
                      rx="8.5"
                      className="mg-tag-bg"
                      stroke={isSel ? col : undefined}
                      strokeWidth={isSel ? 1.3 : 0.8}
                    />
                    <text x={st.x} y={st.y + R + 15.5} textAnchor="middle" className="mg-tag-text">
                      {st.short}
                    </text>
                  </g>
                )
              })}
            </svg>
          </div>

          {/* 冲突变化确认卡片（仅当存在真实前后不一致记忆且用户点开时或直接底部展示） */}
          {filter === 'conflict' && activeConflict ? (
            <div className="mg-diff-box">
              <div className="mg-mem-top">
                <span className="mg-mem-badge" style={{ color: 'var(--mg-c-alert)' }}>
                  前后有变化 · {activeConflict.sharedTopic || '同一主题'}
                </span>
                {conflicts.length > 1 && (
                  <button
                    type="button"
                    className="mg-link-btn"
                    onClick={() => setActiveConflictIdx((activeConflictIdx + 1) % conflicts.length)}
                  >
                    下一组 ({activeConflictIdx + 1}/{conflicts.length})
                  </button>
                )}
              </div>
              <div className="mg-diff-pair">
                <div className="mg-diff-item is-old">
                  <small>更早记住</small>
                  <p>{activeConflict.olderText}</p>
                </div>
                <div className="mg-diff-item is-new">
                  <small>最新记住</small>
                  <p>{activeConflict.newerText}</p>
                </div>
              </div>
              <div className="mg-diff-actions">
                <button type="button" className="mg-act-primary" disabled={resolving} onClick={() => { void resolveConflict(activeConflict, 'newer') }}>
                  以最新的为准
                </button>
                <button type="button" className="mg-act-ghost" disabled={resolving} onClick={() => { void resolveConflict(activeConflict, 'both') }}>
                  两条都保留
                </button>
              </div>
            </div>
          ) : selectedItem ? (
            <div className="mg-detail-box">
              <div className="mg-mem-top">
                <button
                  type="button"
                  className="mg-mem-badge mg-badge-btn"
                  style={{ color: DOMAIN_MAP[selectedItem.domain].colorVar }}
                  onClick={() => setFocusedCluster(selectedItem.domain)}
                >
                  <DomainIcon domain={selectedItem.domain} size={11} />
                  {DOMAIN_MAP[selectedItem.domain].title} · 展开全部 →
                </button>
                <span>{selectedItem.timeLabel}</span>
              </div>
              <p className="mg-mem-text">{selectedItem.row.text}</p>
              <div className="mg-mem-actions">
                {onTogglePin && (
                  <button type="button" onClick={() => onTogglePin(selectedItem.row)}>
                    {selectedItem.row.pinned === true ? '取消置顶' : '置顶'}
                  </button>
                )}
                {onEdit && (
                  <button type="button" onClick={() => onEdit(selectedItem.row)}>编辑</button>
                )}
                {onDelete && (
                  <button type="button" className="mg-btn-danger" onClick={() => onDelete(selectedItem.row)}>遗忘</button>
                )}
              </div>
            </div>
          ) : null}
        </>
      )}
    </section>
  )
}
