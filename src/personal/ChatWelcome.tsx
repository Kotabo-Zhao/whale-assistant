import { memo } from 'react'
import { BookOpen, Hammer, ListTodo } from 'lucide-react'
import { ThemeEmblem } from '../components/ThemeEmblem'
import { PixelDioramaStage } from '../components/PixelDioramaStage'
import { CuteIcon, type CuteIconName } from '../components/CuteIcon'
import { t, useLanguage } from '../i18n'
import { useInterfaceStyle } from '../theme'
import type { AppView } from '../ui/appNavigation'
import grokMark from '../assets/whale-grok-mark.png'

const STARTER_PROMPTS: ReadonlyArray<{ label: string; text: string; icon: CuteIconName }> = [
  { label: '今日待办', text: '帮我梳理一下今天最重要的三件事，按优先级排个顺序。', icon: 'tasks' },
  { label: '查记忆', text: '查一下我之前让你记住的偏好和重要信息。', icon: 'memory' },
  { label: '造小工具', text: '帮我在功能工坊创建一个极简「每日习惯打卡」离线小工具，支持数据持久化。', icon: 'workshop' },
  { label: '设备状态', text: '帮我看看手机电量和当前有没有后台任务在运行。', icon: 'device' },
]

function buildTimeAwareStarters(): ReadonlyArray<{ label: string; text: string; icon: CuteIconName }> {
  const hour = new Date().getHours()
  if (hour >= 5 && hour < 11) {
    return [
      { label: '早安规划', text: '帮我看看今天的日程和未完成待办，按优先级排个上午行动清单。', icon: 'tasks' },
      { label: '查记忆', text: '查一下我之前让你记住的偏好和重要信息。', icon: 'memory' },
      { label: '造小工具', text: '帮我在功能工坊创建一个极简「每日习惯打卡」离线小工具，支持数据持久化。', icon: 'workshop' },
      { label: '设备状态', text: '帮我看看手机电量和当前有没有后台任务在运行。', icon: 'device' },
    ]
  }
  if (hour >= 19 || hour < 5) {
    return [
      { label: '晚间复盘', text: '帮我复盘一下今天还没完成的待办，顺手把需要明天做的重新排一下。', icon: 'tasks' },
      { label: '查记忆', text: '查一下我之前让你记住的偏好和重要信息。', icon: 'memory' },
      { label: '明日提醒', text: '帮我给明天早上定个闹钟或提醒，先问我几点起。', icon: 'notifications' },
      { label: '造小工具', text: '帮我在功能工坊创建一个极简「每日习惯打卡」离线小工具，支持数据持久化。', icon: 'workshop' },
    ]
  }
  return STARTER_PROMPTS
}

export const ChatWelcome = memo(function ChatWelcome({ activeAvatar, name, onNavigate, send }: {
  activeAvatar: string; name: string; onNavigate: (view: AppView) => void; send: (text: string) => void
}) {
  const style = useInterfaceStyle()
  const en = useLanguage() === 'en'
  const isPixel = style === 'pixel'
  const isPhantom = style === 'phantom'
  const heroMark = style === 'simple' ? grokMark : activeAvatar
  return (
    <div className="whale-chat-empty">
      <div className="whale-hero-stage">
        <ThemeEmblem style={style} />
        {isPixel ? (
          <>
            <PixelDioramaStage />
            <div className="whale-pixel-amano-divider" aria-hidden="true">
              <svg width="210" height="10" viewBox="0 0 105 5" shapeRendering="crispEdges">
                <rect x="0" y="2" width="38" height="1" fill="#d8b467" fillOpacity="0.7" />
                <rect x="42" y="1" width="3" height="3" fill="#9fd3ff" />
                <rect x="51" y="0" width="3" height="5" fill="#f5e2a6" />
                <rect x="50" y="1" width="5" height="3" fill="#d8b467" />
                <rect x="52" y="2" width="1" height="1" fill="#ffffff" />
                <rect x="60" y="1" width="3" height="3" fill="#9fd3ff" />
                <rect x="67" y="2" width="38" height="1" fill="#d8b467" fillOpacity="0.7" />
              </svg>
            </div>
          </>
        ) : (
          <img
            src={heroMark}
            alt=""
            width={style === 'simple' ? 56 : 88}
            height={style === 'simple' ? 56 : 88}
            className="whale-chat-hero-mark"
          />
        )}
      </div>
      <span className="whale-cute-greeting">{isPhantom ? t('预告信已送达——今天要攻略哪座殿堂？') : t('主人，小鲸鱼一直都在哦～')}</span>
      <h2>{name && name + (en ? ', ' : '，')}{t('今天想一起做点什么？')}</h2>
      <div className="whale-quick-hub" aria-label={t('快捷空间')}>
        <button type="button" className="whale-hub-pill" onClick={() => onNavigate('assistant-memory')}>
          {style !== 'simple' ? <CuteIcon name="memory" size={19} /> : <BookOpen size={14} aria-hidden="true" />}
          {t('记忆与资料')}
        </button>
        <button type="button" className="whale-hub-pill" onClick={() => onNavigate('assistant-tasks')}>
          {style !== 'simple' ? <CuteIcon name="tasks" size={19} /> : <ListTodo size={14} aria-hidden="true" />}
          {t('事项与日程')}
        </button>
        <button type="button" className="whale-hub-pill" onClick={() => onNavigate('tools')}>
          {style !== 'simple' ? <CuteIcon name="workshop" size={19} /> : <Hammer size={14} aria-hidden="true" />}
          {t('功能工坊')}
        </button>
      </div>
      <div className="whale-starter-grid">
        {buildTimeAwareStarters().map(item => (
          <button
            key={item.label}
            type="button"
            className="whale-starter-card"
            onClick={() => { send(item.text) }}
          >
            {style !== 'simple' && <CuteIcon name={item.icon} size={28} className="whale-starter-icon" />}
            <strong>{t(item.label)}</strong>
            <span>{item.text}</span>
          </button>
        ))}
      </div>
    </div>
  )
})
