/** Android WebView can lack the asynchronous API. A modal makes the rest of the document inert. */
export async function copyTextToClipboard(text: string): Promise<boolean> {
  if (!text) return false
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch { /* Try the WebView fallback. */ }
  }
  const previous = document.activeElement
  const area = document.createElement('textarea')
  try {
    area.value = text
    area.readOnly = true
    area.style.cssText = 'position:fixed;opacity:0;pointer-events:none'
    const host = previous?.closest('dialog[open]') ?? document.querySelector('dialog[open]') ?? document.body
    host.appendChild(area)
    area.focus({ preventScroll: true })
    area.select()
    return document.execCommand('copy')
  } catch {
    return false
  } finally {
    area.remove()
    if (previous instanceof HTMLElement && previous.isConnected) previous.focus({ preventScroll: true })
  }
}
