import MarkdownIt from 'markdown-it'
import { t } from '../i18n'

export function createRenderer() {
  const inst = new MarkdownIt({ html: false, linkify: true, breaks: true })
  inst.renderer.rules.fence = (tokens, idx) => {
    const token = tokens[idx]
    const lang = (token.info || '').trim().split(/\s+/)[0] || 'text'
    const rawCode = token.content || ''
    const escaped = inst.utils.escapeHtml(rawCode)
    const encoded = encodeURIComponent(rawCode)
    return `<div class="whale-code-block"><div class="whale-code-head"><span class="whale-code-lang">${inst.utils.escapeHtml(lang)}</span><button type="button" class="whale-code-copy-btn" data-code="${encoded}">${inst.utils.escapeHtml(t('复制代码'))}</button></div><pre><code>${escaped}</code></pre></div>`
  }
  inst.renderer.rules.table_open = () => '<div class="whale-table-wrap"><table>'
  inst.renderer.rules.table_close = () => '</table></div>'
  return inst
}

// 修复 CommonMark / markdown-it 在中文紧邻全角标点时 **「...」** 或 **...**： 无法触发加粗的问题（跳过代码块）
const normalizeCjkBold = (raw: string): string => {
  if (!raw.includes('**')) return raw
  return raw
    .split(/(```[\s\S]*?```|`[^`\n]+`)/g)
    .map((seg, idx) => {
      if (idx % 2 === 1) return seg
      return seg.replace(/\*\*([^*\n]+?)\*\*/g, (match, inner: string) => {
        const first = inner[0] || ''
        const last = inner[inner.length - 1] || ''
        if (/[「」『』《》【】（）()“”‘’'"：；，。！？、:!;,.?]/.test(first + last)) {
          return `**\u200B${inner}\u200B**`
        }
        return match
      })
    })
    .join('')
}
export const basicRenderer = createRenderer()
export const hasMath = (text: string) => /\$[^$]+\$|\\\([\s\S]+?\\\)|\\\[[\s\S]+?\\\]/.test(text)

export function renderMessage(text: string, renderer = basicRenderer) {
  return renderer.render(normalizeCjkBold(text))
}
