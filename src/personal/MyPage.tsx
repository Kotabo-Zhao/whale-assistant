import { ArrowLeft, Bell, BookOpen, ChevronRight, Heart, Settings2, Sparkles } from 'lucide-react'
import { useLanguage, t } from '../i18n'
import type { AppView } from '../ui/appNavigation'
import { WhaleMark } from './WhaleMark'

export function MyPage({ back, onNavigate, connected, connect }: {
  back: () => void; onNavigate: (view: AppView) => void; connected: boolean; connect: () => void
}) {
  const en = useLanguage() === 'en'
  const links = [
    { Icon: Sparkles, label: en ? 'Conversation' : '智能对话', go: connected ? () => onNavigate('settings-models') : connect,
      status: connected ? (en ? 'Set up' : '已设置') : (en ? 'Connect' : '去连接') },
    { Icon: Heart, label: en ? 'Your companion' : '小鲸的性格', go: () => onNavigate('assistant-persona') },
    { Icon: BookOpen, label: en ? 'Memory and notes' : '记忆与笔记', go: () => onNavigate('assistant-memory') },
    { Icon: Bell, label: en ? 'Reminders and quiet hours' : '提醒与免打扰', go: () => onNavigate('reminders') },
    { Icon: Settings2, label: en ? 'More settings' : '更多设置', go: () => onNavigate('settings') },
  ]
  return <section className="tide-home tide-me" aria-label={t('我的')}>
    <header className="tide-page-title">
      <button type="button" className="tide-back" onClick={back} aria-label={en ? 'Back' : '返回'}><ArrowLeft size={22}/></button>
      <h1>{t('我的')}</h1><WhaleMark size={32}/>
    </header>
    <div className="tide-list">
      {links.map(({ Icon, label, go, status }) => <button type="button" className="tide-row" key={label} onClick={go}>
        <Icon size={20} strokeWidth={1.8}/><span className="tide-item">{label}</span>{status && <small>{status}</small>}<ChevronRight size={16}/>
      </button>)}
    </div>
  </section>
}
