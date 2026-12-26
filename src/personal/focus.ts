import { dayStart, needsDecision, organize, type DayBook, type DayEntry } from './daybook'

/** Choose one actionable item for the chat. Old background reports stay in the inbox. */
export function focusOf(book: DayBook, now: number): DayEntry | undefined {
  const { pending, next, all } = organize(book, now)
  const urgent = pending.find(item => needsDecision(item) && item.state !== 'candidate')
  const soon = pending.find(item => item.at >= now && item.at <= now + 3_600_000)
  const result = pending.find(item => item.state === 'result')
  const running = pending.find(item => item.state === 'running')
  const today = pending.find(item => item.at >= dayStart(now) && item.at < dayStart(now, 1))
  const report = all.find(item => item.kind === 'updates' && item.at >= dayStart(now) && item.at <= now)
  return urgent ?? soon ?? result ?? today ?? running ?? report ?? next ?? pending[0]
}
