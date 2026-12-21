import { memo, useEffect, useState } from 'react'
import { type basicRenderer, hasMath, renderMessage } from './messageMarkdown'
import { useLanguage } from '../i18n'

let renderer: typeof basicRenderer | undefined

/** Each mounted bubble owns its rendered HTML. Typing in the composer cannot reparse old messages.
 * The formula engine and its fonts never block plain conversations. */
export const ChatMarkdown = memo(function ChatMarkdown({ text, className }: { text: string; className: string }) {
  useLanguage()
  const math = hasMath(text)
  const [enhanced, setEnhanced] = useState(() => renderer)
  useEffect(() => {
    if (!math || enhanced) return
    let alive = true
    void import('./mathRenderer').then(module => {
      renderer = module.mathRenderer
      if (alive) setEnhanced(renderer)
    }).catch(() => { /* Ordinary Markdown remains readable offline if the extra chunk fails. */ })
    return () => { alive = false }
  }, [math, enhanced])
  return <div className={className} dangerouslySetInnerHTML={{ __html: renderMessage(text, math ? enhanced : undefined) }}/>
})
