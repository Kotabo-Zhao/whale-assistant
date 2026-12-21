import { useState } from 'react'
import { MoonStar } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { Persist } from './DayActions'
import { timeOfDay } from './daybook'

const minutes = (field: string) => {
  const [hour, minute] = field.split(':').map(Number)
  return hour * 60 + minute
}

export function QuietHours({ start, end, busy, submit }: {
  start: number; end: number; busy: boolean; submit: Persist
}) {
  const en = useLanguage() === 'en'
  const [from, setFrom] = useState(() => timeOfDay(start))
  const [until, setUntil] = useState(() => timeOfDay(end))
  return <form className="tide-form" onSubmit={event => {
    event.preventDefault()
    if (busy || !from || !until) return
    void submit({ operation: 'quietHoursSet', start: minutes(from), end: minutes(until) },
      en ? 'Quiet hours saved.' : '免打扰时段已保存。')
  }}>
    <div className="tide-form-row">
      <label>{en ? 'Start' : '免打扰开始'}<input required type="time" value={from} onChange={event => setFrom(event.target.value)}/></label>
      <label>{en ? 'End' : '免打扰结束'}<input required type="time" value={until} onChange={event => setUntil(event.target.value)}/></label>
    </div>
    <button className="tide-cta" disabled={busy || !from || !until}>
      <MoonStar size={18}/>{en ? 'Save quiet hours' : '保存免打扰时段'}
    </button>
  </form>
}
