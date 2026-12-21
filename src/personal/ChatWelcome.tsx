import { memo, useState, type RefObject } from 'react'
import { BellRing, ChevronRight, CircleAlert } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { RuntimeBridge } from '../platform/types'
import type { AppView } from '../ui/appNavigation'
import { entryLabel, greeting, needsDecision, organize, relativeTime } from './daybook'
import { useDayBook } from './useDayBook'
import { NameForm } from './DayActions'
import { Sheet } from './Sheet'
import { WhaleCompanion } from './WhaleMark'

const nicknameKey = 'whale.personal.name.v1'
function readName() {
  try { return localStorage.getItem(nicknameKey)?.trim().slice(0, 14) ?? '' } catch { return '' }
}

/** The greeting occupies the empty transcript. The composer and its draft stay in ChatView. */
export const ChatWelcome = memo(function ChatWelcome({ bridge, input, navigate }: {
  bridge: RuntimeBridge; input: RefObject<HTMLTextAreaElement>; navigate: (view: AppView) => void
}) {
  const en = useLanguage() === 'en'
  const { book, now } = useDayBook(bridge)
  const [name, setName] = useState(readName)
  const [edit, setEdit] = useState(false)
  const [error, setError] = useState('')
  const clock = new Date(now)
  const date = en ? clock.toLocaleDateString('en-US', { month: 'long', day: 'numeric', weekday: 'short' })
    : clock.toLocaleDateString('zh-CN', { month: 'long', day: 'numeric' }) + ' · ' + clock.toLocaleDateString('zh-CN', { weekday: 'short' })
  const next = book && organize(book, now).all[0]
  return <div className="tide-home tide-greeting">
    <WhaleCompanion label={en ? 'Chat with Whale' : '和小鲸聊聊'} onClick={() => input.current?.focus()}/>
    <div className="tide-hello">
      <span className="tide-date">{date}</span>
      <h1><button type="button" onClick={() => { setError(''); setEdit(true) }} aria-label={en ? 'Set my name' : '设置称呼'}>
        {greeting(clock.getHours(), en)}{name && <span>{en ? ', ' : '，'}{name}</span>}
      </button></h1>
    </div>
    {next && <button type="button" className="tide-next" onClick={() => navigate('agenda')}>
      {needsDecision(next) ? <CircleAlert size={17}/> : <BellRing size={17}/>}
      <b>{needsDecision(next) || !next.at || next.kind === 'updates'
        ? entryLabel(next, now, en) : relativeTime(next.at, now, en, true)}</b>
      <span>{next.title}</span><ChevronRight size={15}/>
    </button>}
    {edit && <Sheet title={en ? 'Your greeting' : '专属问候'} onClose={() => setEdit(false)}>
      <NameForm value={name} save={value => {
        try {
          localStorage.setItem(nicknameKey, value)
          setName(value)
          setEdit(false)
        } catch { setError(en ? 'Cannot save this name.' : '称呼没能保存，请再试一次。') }
      }}/>
      {error && <p className="tide-note warning" role="alert">{error}</p>}
    </Sheet>}
  </div>
})
