/** Panel entries preserve the current page’s back target and are replaced when navigating away. */
export function pageState(): Record<string, unknown> {
  const state: unknown = window.history.state
  return state && typeof state === 'object' && !Array.isArray(state) ? state as Record<string, unknown> : {}
}
