import { useEffect, useMemo, useState } from 'react'
import { BookOpen, Bookmark, CalendarDays, ChevronRight, Files, ListChecks } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { RuntimeBridge, WhaleSource } from '../platform/types'
import { Sheet } from './Sheet'
import { sourceLinks } from './sourceLinks'

type SourceRow = WhaleSource & { state: string; title?: string; text?: string; at?: number; updatedAt?: number }

function readRows(data: unknown, refs: WhaleSource[]): SourceRow[] {
  return refs.map(ref => {
    const found = Array.isArray(data) && data.find((item: unknown) => {
      const row = item as WhaleSource | null
      return row && row.id === ref.id && row.kind === ref.kind && ref.revision === row.revision
    }) as SourceRow | false
    if (found && found.state === 'current' && typeof found.text === 'string' && found.text.trim()) return found
    return { ...ref, state: found && found.state === 'changed' ? 'changed' : 'unavailable' }
  })
}

function SourceItem({ row }: { row: SourceRow }) {
  const en = useLanguage() === 'en'
  const [full, expand] = useState(false)
  const schedule = row.kind === 'routines' || row.kind === 'reminders'
  const memory = row.kind === 'memory'
  const task = row.kind === 'tasks'
  const Icon = schedule ? CalendarDays : task ? ListChecks : memory ? Bookmark : BookOpen
  const label = schedule ? (en ? 'Schedule' : '安排')
    : task ? (en ? 'Open to-do' : '未完成待办')
    : memory ? (en ? 'Memory' : '已确认记忆') : (en ? 'Library' : '本地资料')
  const title = typeof row.title === 'string' ? row.title : ''
  const ts = schedule ? row.at : row.updatedAt
  const when = typeof ts === 'number' && ts > 0 && Number.isFinite(new Date(ts).getTime()) ? new Date(ts).toLocaleString(en ? 'en-US' : 'zh-CN', {
    year: 'numeric', month: 'short', day: 'numeric', ...(schedule ? { hour: '2-digit', minute: '2-digit', hour12: false } : {}),
  }) : ''
  const body = row.state === 'current' ? (row.text || '') : ''
  const long = body.length > 330
  return <section className="source-original">
    <div><Icon size={15} aria-hidden="true"/><strong>{label}</strong>{when && <time>{when}</time>}</div>
    {row.state === 'current' ? <>
      {title && !body.startsWith(title) && <h3 dir="auto">{title}</h3>}
      <p dir="auto">{long && !full ? body.slice(0, 300) + '…' : body}</p>
      {long && <button type="button" aria-expanded={full} onClick={() => expand(!full)}>
        {full ? (en ? 'Show less' : '收起') : (en ? 'Read full text' : '展开原文')}
      </button>}
    </> : <p className="source-unavailable">{row.state === 'changed'
      ? (en ? 'Updated since this reply. The earlier version is unavailable.' : '原文已更新，无法核对当时的版本。')
      : (en ? 'This source is no longer available.' : '这条来源已删除或暂时无法访问。')}</p>}
  </section>
}

export function MessageSources({ sources, bridge, saved = false }: {
  sources: WhaleSource[]; bridge: RuntimeBridge; saved?: boolean
}) {
  const en = useLanguage() === 'en'
  const refs = useMemo(() => sourceLinks(sources), [sources])
  const [open, show] = useState(false)
  const [ticket, retry] = useState(0)
  const [rows, setRows] = useState<SourceRow[] | 'error'>()
  useEffect(() => {
    if (!open || !refs.length) return
    let current = 0
    const load = () => {
      const revision = ++current
      setRows(undefined)
      if (document.hidden) return
      void Promise.resolve().then(() => bridge.companionDashboard({ operation: 'personalSources', sources: refs }))
        .then(data => { if (revision === current) setRows(readRows(data.items, refs)) })
        .catch(() => { if (revision === current) setRows('error') })
    }
    load()
    document.addEventListener('visibilitychange', load)
    return () => { current++; document.removeEventListener('visibilitychange', load) }
  }, [bridge, open, refs, ticket])
  if (!refs.length) return null
  const title = saved && refs.length === 1 && refs[0].kind === 'knowledge'
    ? (en ? 'Open saved note' : '查看已存笔记') : (en ? 'Sources' : '查看依据')
  return <>
    <button className="whale-source-link" type="button" onClick={() => show(true)} aria-haspopup="dialog">
      <Files size={15} aria-hidden="true"/>{title}
      {refs.length > 1 && <span>{refs.length}</span>}<ChevronRight size={15} aria-hidden="true"/>
    </button>
    {open && <Sheet title={title} onClose={() => { show(false); setRows(undefined) }}>
      {!rows && <p role="status">{en ? 'Checking originals…' : '正在核对原文…'}</p>}
      {rows === 'error' ? <button type="button" className="tide-secondary" onClick={() => retry(n => n + 1)}>
        {en ? 'Could not read sources. Retry' : '暂时无法读取，点此重试'}
      </button> : rows?.map(row => <SourceItem key={row.kind + row.id} row={row}/>)}
    </Sheet>}
  </>
}
