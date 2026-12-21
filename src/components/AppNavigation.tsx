import { CalendarDays, MessageCircle, UserRound } from 'lucide-react'
import { t, useLanguage } from '../i18n'
import { hasMainTabs, primaryDestination, type AppView, type PrimaryDestination } from '../ui/appNavigation'

interface NavigationProps {
  activeView: AppView
  onNavigate: (view: PrimaryDestination) => void
  unread?: boolean
}

export function AppNavigation({ activeView, onNavigate, unread }: NavigationProps) {
  const en = useLanguage() === 'en'
  if (!hasMainTabs(activeView)) return null
  const current = primaryDestination(activeView)
  const destinations = [
    { view: 'whale-chat', label: en ? 'Whale' : '小鲸', Icon: MessageCircle },
    { view: 'agenda', label: en ? 'Plan' : '安排', Icon: CalendarDays },
    { view: 'me', label: t('我的'), Icon: UserRound },
  ] as const
  return <nav className="bottom-navigation tide-bar" aria-label={t('应用导航')}>
    {destinations.map(({ view, label, Icon }) =>
      <button key={view} type="button" className={'bottom-navigation-item' + (current === view ? ' is-active' : '')}
        aria-label={label} aria-current={current === view ? 'page' : undefined} onClick={() => onNavigate(view)}>
        <span className="tide-nav-glyph"><Icon size={21} strokeWidth={current === view ? 2.2 : 1.8} aria-hidden="true" />
          {view === 'whale-chat' && current !== view && unread && <i/>}
        </span><span>{label}</span>
      </button>)}
  </nav>
}
