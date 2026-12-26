import { memo, useEffect, useRef, useState } from 'react'
import {
  AlarmClock, ArrowUpRight, BookOpen, CalendarDays, Check, ChevronRight, Compass, MessageCircle,
  NotebookPen, RefreshCw,
} from 'lucide-react'
import { ThemeEmblem } from '../components/ThemeEmblem'
import { PixelDioramaStage } from '../components/PixelDioramaStage'
import { useLanguage } from '../i18n'
import { useInterfaceStyle } from '../theme'
import type { RuntimeBridge } from '../platform/types'
import type { AppView } from '../ui/appNavigation'
import { entryLabel, greeting, needsDecision, relativeTime, type DayEntry } from './daybook'
import { useDayBook } from './useDayBook'
import { Preparation } from './Preparation'
import { focusOf } from './focus'
import { Details, ReminderForm, type Persist } from './DayActions'
import { Sheet } from './Sheet'
import { saveLocal } from './localSave'
import grokMark from '../assets/whale-grok-mark.png'

type Props = {
  activeAvatar: string
  name: string
  bridge: RuntimeBridge
  onNavigate: (view: AppView) => void
  onLocal: (panel: 'remind' | 'note' | 'routine') => void
  onGuide: () => void
  onPrepare?: (text: string) => void
  onResume: (session: string, errand?: string) => void
  notify: (permission: boolean) => void
  recent?: { id: string; title: string }
  locked: boolean
  shortcutsOpen: boolean
}

export const ChatWelcome = memo(function ChatWelcome({
  activeAvatar, name, bridge, onNavigate, onLocal, onGuide, onPrepare, onResume, notify, recent, locked, shortcutsOpen,
}: Props) {
  const style = useInterfaceStyle()
  const en = useLanguage() === 'en'
  const { book, failure, now, refresh } = useDayBook(bridge)
  const [selected, select] = useState<DayEntry>()
  const [editing, edit] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [receipt, setReceipt] = useState('')
  const submitting = useRef(false)
  useEffect(() => {
    if (!receipt) return
    const timer = window.setTimeout(() => setReceipt(''), 3800)
    return () => window.clearTimeout(timer)
  }, [receipt])
  const date = new Date(now)
  const heading = greeting(date.getHours(), en) + (name ? (en ? ', ' : '，') + name : '')
  const dateText = date.toLocaleDateString(en ? 'en-US' : 'zh-CN', { weekday: 'short', month: 'short', day: 'numeric' })
  const focus = book && !failure ? focusOf(book, now) : undefined
  const retry = failure || !!book?.issues.length
  const clear = book && !retry && !book.moreTasks && !focus
  const close = () => { select(undefined); edit(false); setError('') }
  const open = (item: DayEntry) => {
    if (item.kind === 'errands' || item.kind === 'updates') {
      if (item.session) onResume(item.session, item.kind === 'errands' ? item.id : undefined)
      else onNavigate('assistant-progress')
    } else select(item)
  }
  const persist: Persist = async (request, text) => {
    if (submitting.current) return
    submitting.current = true
    setBusy(true)
    setError('')
    try {
      const result = await saveLocal(bridge, request, text, en)
      if (result.ok) {
        close()
        setReceipt(result.text)
      } else setError(result.text)
      await refresh()
    } finally {
      submitting.current = false
      setBusy(false)
    }
  }
  const shortcuts = [
    { icon: Compass, label: en ? 'On screen' : '随行控屏', run: onGuide },
    { icon: AlarmClock, label: en ? 'Reminder' : '提醒我', run: () => onLocal('remind') },
    { icon: NotebookPen, label: en ? 'Quick note' : '随手记', run: () => onLocal('note') },
    { icon: BookOpen, label: en ? 'Memory' : '记忆资料', run: () => onNavigate('assistant-memory') },
  ]

  return (
    <div className="whale-chat-empty daily-welcome">
      <div className="daily-intro">
        <div className="whale-hero-stage">
          <ThemeEmblem style={style} />
          {style === 'pixel' ? <PixelDioramaStage /> : (
            <img src={style === 'simple' ? grokMark : activeAvatar} alt="" width={72} height={72} className="whale-chat-hero-mark"/>
          )}
        </div>
        <div className="daily-greeting">
          <h2>{heading}</h2>
          <p>{en ? 'What can I take care of?' : '今天有什么事交给我？'}</p>
        </div>
      </div>

      <div className="daily-actions">
        <section className="daily-brief" aria-label={en ? 'Your day' : '今日安排'}>
          <button type="button" className={clear ? 'daily-calendar daily-empty' : 'daily-calendar'} onClick={() => onNavigate('agenda')}>
            <CalendarDays size={17} aria-hidden="true"/>
            <span>{dateText}</span>
            <span>{clear ? (en ? 'Nothing scheduled' : '今天暂无安排') : (en ? 'Schedule' : '全部安排')}</span>
            <ChevronRight size={15} aria-hidden="true"/>
          </button>
          {focus && (
            <button type="button" className="daily-item" data-attention={needsDecision(focus)} disabled={locked} onClick={() => open(focus)}>
              <span className="daily-caption">
                <span>{entryLabel(focus, now, en)}</span>
                {focus.at > 0 && <time dateTime={new Date(focus.at).toISOString()}>{relativeTime(focus.at, now, en, true)}</time>}
              </span>
              <strong dir="auto">{focus.title}</strong>
              {focus.hint && <small>{focus.hint}</small>}
              <ArrowUpRight aria-hidden="true" size={18}/>
            </button>
          )}
          {book && !retry && onPrepare &&
            <Preparation book={book} bridge={bridge} now={now} focus={focus} prepare={onPrepare} locked={locked}/>}
          {retry && <button type="button" className="daily-retry" onClick={() => void refresh()}>
            <RefreshCw size={15}/>{en ? 'Some items are unavailable. Retry' : '部分安排未能读取，点此重试'}
          </button>}
          {!book && !failure && <span className="daily-loading" role="status">{en ? 'Checking your day…' : '正在查看安排…'}</span>}
          {recent && recent.id !== focus?.session && (
            <button type="button" className="daily-recent" disabled={locked} onClick={() => onResume(recent.id)}>
              <MessageCircle size={16} aria-hidden="true"/>
              {en ? 'Continue' : '继续聊'}<span dir="auto">{recent.title}</span><ChevronRight size={15} aria-hidden="true"/>
            </button>
          )}
        </section>

        {!shortcutsOpen && <div className="daily-shortcuts" role="group" aria-label={en ? 'Quick actions' : '快捷操作'}>
          {shortcuts.map(({ icon: Icon, label, run }) => (
            <button type="button" key={label} disabled={locked} onClick={run}>
              <span><Icon size={21} strokeWidth={1.9} aria-hidden="true"/></span>{label}
            </button>
          ))}
        </div>}
      </div>
      {receipt && <div role="status" className="daily-receipt"><Check size={16}/>{receipt}</div>}

      {selected && <Sheet title={editing ? (en ? 'Reminder' : '安排提醒') : (en ? 'Details' : '查看安排')} onClose={close} busy={busy}>
        {editing
          ? <ReminderForm initial={selected} status={book?.notifications} submit={persist} busy={busy} notify={() => notify(book?.notifications === 'PERMISSION_DENIED')}/>
          : <Details row={selected} now={now} submit={persist} busy={busy} edit={() => edit(true)}
              chat={() => open(selected)} more={() => onNavigate('assistant-todos')}/>}
        {error && <p className="tide-note warning" role="alert">{error}</p>}
      </Sheet>}
    </div>
  )
})
