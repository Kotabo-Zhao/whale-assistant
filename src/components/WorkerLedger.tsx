import { useState } from 'react'
import { Plus, RefreshCw } from 'lucide-react'
import { runtimeBridge } from '../platform/native'
import { useLanguage } from '../i18n'
import { useWorkers } from '../personal/useWorkers'
import { WorkerDetail, WorkerRow } from '../personal/WorkerDetail'
import type { WorkerGroup } from '../personal/workers'

export function WorkerLedger({ start }: { start?: (goal?: string) => void }) {
  const en = useLanguage() === 'en'
  const desk = useWorkers(runtimeBridge)
  const [filter, setFilter] = useState<WorkerGroup | 'all'>('all')
  const selected = desk.items?.filter(row => filter === 'all' || row.group === filter)
  return <div className="job-list">
    <div className="job-toolbar">
      <select aria-label={en ? 'Task status' : '任务状态'} value={filter}
        onChange={event => setFilter(event.target.value as WorkerGroup | 'all')}>
        <option value="all">{en ? 'All tasks' : '全部任务'}</option>
        <option value="attention">{en ? 'Needs you' : '等你处理'}</option>
        <option value="active">{en ? 'In progress' : '处理中'}</option>
        <option value="finished">{en ? 'Finished' : '已结束'}</option>
      </select>
      <button type="button" aria-label={en ? 'Refresh tasks' : '刷新任务'} onClick={() => void desk.read()}><RefreshCw size={17}/></button>
      {start && <button type="button" className="job-new" onClick={() => start()}><Plus size={16}/>{en ? 'New task' : '新任务'}</button>}
    </div>
    {desk.failed && <p role="alert">{en ? 'Could not refresh tasks.' : '暂时无法刷新后台任务。'}</p>}
    {!desk.failed && !selected?.length && <p className="job-empty">{!desk.items ? (en ? 'Loading…' : '读取中…')
      : filter === 'all' ? (en ? 'Start a task and keep chatting while Whale works.' : '把事情交给小鲸，处理期间可以继续聊天。')
        : en ? 'No matching tasks' : '暂无匹配的任务'}</p>}
    <div className="job-rows">{selected?.map(item => <WorkerRow key={item.id} item={item} onOpen={() => desk.open(item)}/>)}</div>
    {desk.selected && <WorkerDetail bridge={runtimeBridge} initial={desk.selected} drafts={desk.drafts}
      onClose={() => desk.open(null)} onEdit={start} changed={desk.changed}/>}
  </div>
}
