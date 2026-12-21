import { Bell, BookOpen, ChevronRight, Heart, Settings2, Sparkles, type LucideIcon } from 'lucide-react'
import { useLanguage, t } from '../i18n'
import type { AppView } from '../ui/appNavigation'
import { PageHeader } from './PageHeader'
import { WhaleMark } from './WhaleMark'

type Link = { icon: LucideIcon; label: string; open: () => void; value?: string }

export function MyPage({ onNavigate, connected, connect, model }: {
  onNavigate: (view: AppView) => void; connected: boolean; connect: () => void; model: () => void
}) {
  const en = useLanguage() === 'en'
  const personal: Link[] = [
    { icon: Heart, label: en ? 'Your companion' : '小鲸的性格', open: () => onNavigate('assistant-persona') },
    { icon: BookOpen, label: en ? 'Memory and notes' : '记忆与笔记', open: () => onNavigate('assistant-memory') },
  ]
  const preferences: Link[] = [
    { icon: Sparkles, label: en ? 'Chat service' : '对话服务', open: connected ? model : connect,
      value: connected ? (en ? 'Set up' : '已设置') : (en ? 'Connect' : '去连接') },
    { icon: Bell, label: en ? 'Notifications and quiet hours' : '通知与免打扰', open: () => onNavigate('reminders') },
    { icon: Settings2, label: en ? 'App settings' : '应用设置', open: () => onNavigate('settings') },
  ]
  const group = (items: Link[], title: string) => <section className="tide-list" aria-label={title}>
    {items.map(({ icon: Icon, label, open, value }) => <button type="button" className="tide-row" key={label} onClick={open}>
      <Icon size={20} strokeWidth={1.8}/><span className="tide-item">{label}</span>
      {value && <small>{value}</small>}<ChevronRight size={16}/>
    </button>)}
  </section>
  return <section className="tide-home tide-me" aria-label={t('我的')}>
    <PageHeader title={t('我的')}><WhaleMark size={38}/></PageHeader>
    {group(personal, en ? 'Personal' : '我的小鲸')}
    {group(preferences, en ? 'Preferences' : '偏好设置')}
  </section>
}
