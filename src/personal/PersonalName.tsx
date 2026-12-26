import { useState } from 'react'
import { ChevronRight, UserRound } from 'lucide-react'
import { useLanguage } from '../i18n'
import { nicknameKey, readName } from './nickname'
import { Sheet } from './Sheet'

export function NameForm({ saved }: { saved: (value: string) => void }) {
  const en = useLanguage() === 'en'
  const [name, setName] = useState(readName)
  const [failed, setFailed] = useState(false)
  return <form className="tide-form" onSubmit={event => {
    event.preventDefault()
    const value = name.trim()
    try {
      if (value) localStorage.setItem(nicknameKey, value)
      else localStorage.removeItem(nicknameKey)
    } catch { setFailed(true); return }
    saved(value)
  }}>
    <label>{en ? 'What should I call you?' : '希望小鲸怎么称呼你？'}
      <input data-focus maxLength={14} value={name} autoComplete="nickname"
        onChange={event => { setName(event.target.value); setFailed(false) }} placeholder={en ? 'Your name' : '你的昵称'}/>
    </label>
    <p>{en ? 'For greetings on this device. Leave blank to remove.' : '只用于本机问候，留空就可以取消。'}</p>
    {failed && <p role="alert">{en ? 'Could not save name' : '未能保存称呼'}</p>}
    <button type="submit" className="tide-cta">{en ? 'Save' : '保存称呼'}</button>
  </form>
}

export function PersonalName() {
  const en = useLanguage() === 'en'
  const [open, setOpen] = useState(false)
  const title = en ? 'My name' : '我的称呼'
  return <>
    <button type="button" className="management-row personal-name" onClick={() => setOpen(true)}>
      <span className="management-icon"><UserRound size={20}/></span>
      <span className="management-copy"><strong>{title}</strong>
        <span dir="auto">{readName() || (en ? 'Add' : '添加')}</span></span><ChevronRight size={18}/>
    </button>
    {open && <Sheet title={title} onClose={() => setOpen(false)}>
      <NameForm saved={() => setOpen(false)}/>
    </Sheet>}
  </>
}
