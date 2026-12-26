export const appViews = [
  'agenda',
  'agenda-today',
  'agenda-tomorrow',
  'agenda-review',
  'reminders',
  'conversation',
  'whale-chat',
  'harness',
  'assistant-memory',
  'assistant-tasks',
  'assistant-progress',
  'assistant-workers',
  'assistant-todos',
  'assistant-persona',
  'sessions',
  'settings',
  'settings-advanced',
  'settings-services',
  'settings-extensions',
  'settings-models',
  'settings-runtime',
  'settings-terminal',
  'settings-device-shell',
  'settings-diagnostics',
  'settings-automation',
  'settings-automation-accessibility',
  'settings-automation-subscreen',
  'settings-automation-params',
  'settings-runtime-connection',
  'settings-runtime-keepalive',
  'settings-terminal-typography',
  'settings-terminal-background',
  'settings-diagnostics-log',
  'settings-diagnostics-capability',
  'settings-diagnostics-feedback',
  'environment',
  'tools',
  'plugins',
  'versions',
  'files',
] as const

export type AppView = typeof appViews[number]
const knownViews = new Set<string>(appViews)
export function isAppView(value: unknown): value is AppView {
  return typeof value === 'string' && knownViews.has(value)
}

export function needsDeviceStatus(view: AppView) {
  return view === 'settings-advanced' || view === 'settings-device-shell' || view.startsWith('settings-automation') ||
    view.startsWith('settings-runtime') || view === 'conversation' || view === 'environment'
}

export type PrimaryDestination = 'whale-chat' | 'assistant-tasks' | 'tools' | 'settings'

/** Which main area owns this feature? */
export function primaryDestination(view: AppView): PrimaryDestination {
  switch (view) {
    case 'whale-chat':
    case 'sessions':
    case 'conversation':
    case 'harness':
      return 'whale-chat'
    case 'tools':
    case 'plugins':
      return 'tools'
    case 'agenda':
    case 'agenda-today':
    case 'agenda-tomorrow':
    case 'agenda-review':
    case 'assistant-tasks':
    case 'assistant-progress':
    case 'assistant-workers':
    case 'assistant-todos':
      return 'assistant-tasks'
    default:
      return 'settings'
  }
}

export function hasMainTabs(view: AppView) {
  return view === 'whale-chat' || view === 'assistant-tasks' || view === 'tools' || view === 'settings'
}
