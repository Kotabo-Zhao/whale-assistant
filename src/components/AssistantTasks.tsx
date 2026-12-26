import { useState } from 'react'
import { useLanguage } from '../i18n'
import { PageHeader } from '../personal/PageHeader'
import { TodoList } from '../personal/TodoList'
import { runtimeBridge } from '../platform/native'
import './AssistantTasks.css'
import { WorkerLedger } from './WorkerLedger'
import { AssistantBriefings } from './AssistantBriefings'

export function AssistantTasks({ onOpenSession, back, showWorkers = false, startWorker, notifications }: {
  startWorker?: (goal?: string) => void
  notifications?: (permission: boolean) => void
  back?: () => void
  onOpenSession?: (id: string) => void
  showWorkers?: boolean
}) {
  const en = useLanguage() === 'en'
  const [section, setSection] = useState<'briefings' | 'agents'>(showWorkers ? 'agents' : 'briefings')
  if (!onOpenSession && !showWorkers) return <TodoList bridge={runtimeBridge} back={back} notifications={notifications}/>
  return <section className="assistant-tasks" aria-labelledby="assistant-tasks-title">
    <PageHeader title={showWorkers ? (en ? 'Background tasks' : '后台任务')
      : (en ? 'Progress' : '委托进展')} id="assistant-tasks-title" back={back}/>
    {onOpenSession && !showWorkers && <nav className="task-destinations" aria-label={en ? 'Progress' : '委托进展'}>
      {([['briefings', en ? 'Updates' : '小鲸近况'], ['agents', en ? 'Background tasks' : '后台任务']] as const).map(([value, title]) =>
        <button key={value} type="button" aria-pressed={section === value} onClick={() => setSection(value)}>{title}</button>)}
    </nav>}
    {section === 'agents' && <WorkerLedger start={startWorker} />}
    {section === 'briefings' && onOpenSession && <AssistantBriefings onOpenSession={onOpenSession} />}
  </section>
}
