export const appViews = [
  'me',
  'agenda',
  'reminders',
  'conversation',
  'whale-chat',
  'harness',
  'assistant-memory',
  'assistant-tasks',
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

export type PrimaryDestination = 'whale-chat' | 'agenda' | 'me'

/** Which main area owns this feature? A shortcut never becomes a fourth tab. */
export function primaryDestination(view: AppView): PrimaryDestination {
  switch (view) {
    case 'whale-chat':
    case 'sessions':
    case 'conversation':
    case 'harness':
      return 'whale-chat'
    case 'agenda':
    case 'assistant-tasks':
    case 'assistant-todos':
      return 'agenda'
    default:
      return 'me'
  }
}

export function hasMainTabs(view: AppView) {
  return view === 'whale-chat' || view === 'agenda' || view === 'me'
}
