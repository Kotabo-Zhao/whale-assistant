import { useSyncExternalStore } from 'react'
import { CalendarDays, LayoutGrid, History, MessageSquare, UserRound } from 'lucide-react'
import grokMark from '../assets/whale-grok-mark.png'
import whaleChanBadge from '../assets/whale-chan-badge.png'
import phantomAvatar from '../assets/phantom-avatar.png'
import pixelWhaleAvatar from '../assets/pixel-sprites/whale-maid-avatar.png'
import { CuteIcon, type CuteIconName } from './CuteIcon'
import { t, useLanguage } from '../i18n'
import { useInterfaceStyle } from '../theme'
import { primaryDestination, type AppView, type PrimaryDestination, hasMainTabs } from '../ui/appNavigation'

const sidebarQuery = '(min-width: 900px), (min-width: 600px) and (orientation: landscape)'

function subscribeWidth(update: () => void) {
  const media = window.matchMedia?.(sidebarQuery)
  media?.addEventListener?.('change', update)
  return () => media?.removeEventListener?.('change', update)
}

function useSidebar() {
  return useSyncExternalStore(subscribeWidth, () => window.matchMedia?.(sidebarQuery)?.matches ?? false, () => false)
}

interface AppSidebarProps {
  activeView: AppView
  unread?: boolean
  onNavigate: (view: PrimaryDestination) => void
}

/** 移动端与侧栏共享四个主要入口。 */
const destinations: ReadonlyArray<{ view: PrimaryDestination; label: string; Icon: typeof MessageSquare; cuteIcon: CuteIconName }> = [
  { view: 'whale-chat', label: '对话', Icon: MessageSquare, cuteIcon: 'chat' },
  { view: 'assistant-tasks', label: '安排', Icon: CalendarDays, cuteIcon: 'tasks' },
  { view: 'tools', label: '工具', Icon: LayoutGrid, cuteIcon: 'workshop' },
  { view: 'settings', label: '我的', Icon: UserRound, cuteIcon: 'me' },
]

function DestinationButtons({ activeView, onNavigate, unread, mobile }: AppSidebarProps & { mobile?: boolean }) {
  const en = useLanguage() === 'en'
  const parent = primaryDestination(activeView)
  const style = useInterfaceStyle()
  return <>{destinations.map(({ view, label, Icon, cuteIcon }) => {
    const active = parent === view
    return <button key={view} type="button" className={[(mobile ? 'bottom-navigation-item' : 'sidebar-item'), active ? 'is-active' : ''].join(' ')}
      aria-label={t(label)} aria-current={active ? 'page' : undefined} title={t(label)} onClick={() => onNavigate(view)}>
      {style !== 'simple' ? <CuteIcon name={cuteIcon} size={mobile ? 24 : 22} /> : <Icon size={20} aria-hidden="true" />}<span>{en && view === 'whale-chat' ? 'Chat' : t(label)}{unread && view === 'whale-chat' && !active && <i className="chat-status-dot"/>}</span></button>
  })}</>
}

export function AppSidebar({ activeView, onNavigate, unread, sessions }: AppSidebarProps & { sessions: () => void }) {
  useLanguage()
  const style = useInterfaceStyle()
  if (!useSidebar()) return null
  const brandMark = style === 'simple' ? grokMark : (style === 'phantom' ? phantomAvatar : (style === 'pixel' ? pixelWhaleAvatar : whaleChanBadge))
  return <aside className="app-sidebar" aria-label={t('应用导航')}>
    <button className="sidebar-mark" type="button" aria-label={t('鲸鱼助手')} title={t('鲸鱼助手')} onClick={() => onNavigate('whale-chat')}>
      <img className="app-mark" src={brandMark} alt="" width={28} height={28}/><span>{t('鲸鱼助手')}</span></button>
    <nav className="sidebar-nav"><DestinationButtons unread={unread} activeView={activeView} onNavigate={onNavigate}/></nav>
    <div className="sidebar-bottom"><button className={'sidebar-item' + (activeView === 'sessions' ? ' is-active' : '')}
      aria-label={t('会话管理')} title={t('会话管理')} type="button" onClick={sessions}>
      {style !== 'simple' ? <CuteIcon name="history" size={21} /> : <History size={18}/>} <span>{t('会话')}</span></button></div>
  </aside>
}
export function BottomNavigation(props: AppSidebarProps) {
  useLanguage()
  if (useSidebar() || !hasMainTabs(props.activeView)) return null
  return <nav className="bottom-navigation" aria-label={t('底部导航')}><DestinationButtons {...props} mobile /></nav>
}
