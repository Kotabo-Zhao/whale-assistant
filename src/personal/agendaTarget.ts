import type { WhaleNativeChatStep } from '../platform/types'
import type { AgendaTarget } from './PlanPage'

const keyPattern = /^(reminders|routines|tasks):([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})$/u

export function agendaTarget(step: WhaleNativeChatStep): AgendaTarget | undefined {
  if (!step.ok || (step.tool !== 'whale_reminder_set' && step.tool !== 'whale_secretary_add')) return
  const match = keyPattern.exec(step.detail || '')
  if (!match || (step.tool === 'whale_secretary_add') !== (match[1] === 'tasks')) return
  return { kind: match[1] as AgendaTarget['kind'], id: match[2] }
}
