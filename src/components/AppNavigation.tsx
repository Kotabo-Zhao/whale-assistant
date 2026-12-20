import { CalendarDays, House, MessageCircle, UserRound, type LucideIcon } from 'lucide-react'
import { t, useLanguage } from '../i18n'
import { primaryDestination, type AppView } from '../ui/appNavigation'

interface NavigationProps {
  activeView: AppView
  onNavigate: (view: AppView) => void
  unread?: boolean
}

/** Today has only three top actions. Detail pages with a back affordance need no second bar. */
export function AppNavigation({ activeView, onNavigate, unread }: NavigationProps) {
  const parent = primaryDestination(activeView)
  const en = useLanguage() === 'en'
  if (['whale-chat','agenda','me'].includes(activeView)) return null
  const home = activeView === 'today'
  const destinations: { view: AppView; label: string; Icon: LucideIcon }[] = [
    { view: 'today', label: en ? 'Today' : '今天', Icon: House },
    { view: 'whale-chat', label: t('对话'), Icon: MessageCircle },
    { view: 'agenda', label: en ? 'Plan' : '安排', Icon: CalendarDays },
    { view: 'me', label: t('我的'), Icon: UserRound },
  ]
  return <nav className={'bottom-navigation tide-bar' + (home ? ' is-home' : '')} aria-label={t('应用导航')}>
    {destinations.filter(d => !home || d.view !== 'today').map(({ view, label, Icon }) => {
      const active = primaryDestination(view) === parent || (view === 'whale-chat' && parent === 'harness') ||
        (view === 'me' && (parent === 'tools' || parent === 'assistant-memory'))
      return <button key={view} type="button" className={'bottom-navigation-item' + (active ? ' is-active' : '')}
        aria-label={label} aria-current={active ? 'page' : undefined} title={label} onClick={() => onNavigate(view)}>
        <span className="tide-nav-glyph"><Icon size={21} strokeWidth={active ? 2.3 : 1.8} aria-hidden="true" />
          {view === 'whale-chat' && unread && !active && <i/>}
        </span>{!home && <span>{label}</span>}</button>
    })}
  </nav>
}
