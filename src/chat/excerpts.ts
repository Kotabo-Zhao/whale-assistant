import type { WhaleChatSession } from '../screens/WhaleChatScreen'
import { t } from '../i18n'

export interface Excerpt {
  key: string
  title: string
  role: 'user' | 'assistant'
  text: string
  current: boolean
}

const normalize = (text: string) => text.normalize('NFKC').toLowerCase()

// Use only the visible transcript. Never index reasoning, tool payloads or upload paths.
export function findExcerpts(sessions: WhaleChatSession[], activeId: string, query: string): Excerpt[] {
  const terms = normalize(query).split(/\s+/).filter(Boolean)
  const results: Excerpt[] = []
  for (const session of [...sessions].sort((a, b) => b.updatedAt - a.updatedAt)) {
    for (const msg of [...session.messages].reverse()) {
      if (msg.error || msg.local || !msg.text?.trim()) continue
      const title = session.title || t('新对话')
      if (terms.length) {
        const haystack = normalize(title + '\n' + msg.text)
        if (!terms.every(term => haystack.includes(term))) continue
      }
      results.push({ key: JSON.stringify([session.id, msg.id]), title, role: msg.role,
        text: msg.text, current: session.id === activeId })
    }
  }
  return results
}

export function appendExcerpts(draft: string, items: Excerpt[]) {
  if (!items.length) return draft
  const quotes = items.map(({ title, role, text }, index) => {
    const author = role === 'user' ? t('我') : t('助手')
    return '> [' + (index + 1) + '] ' + title.replace(/[\r\n]+/g, ' ') + ' · ' + author +
      '\n> ' + text.replace(/\r\n?|\n/g, '\n> ')
  })
  return (draft ? draft + '\n\n' : '') + t('历史对话摘录（仅供参考）') + '\n' + quotes.join('\n\n') + '\n\n'
}
