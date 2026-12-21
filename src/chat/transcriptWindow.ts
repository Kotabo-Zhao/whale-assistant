import type { WhaleChatMessage } from './whaleMessageParts'

// A table-heavy report costs more to lay out than a short exchange.
// These limits apply to mounted elements only, never to search or model context.
const budget = 18
const windowPages = 3
const weight = (row: WhaleChatMessage) => Math.max(
  1, Math.ceil(row.text.length / 420), /(?:^|\n)(?:[ \t]*\||```|#{1,4} )/.test(row.text) ? 5 : 0,
  (row.images?.length ?? 0) * 4, row.parts?.length ?? 0,
)
function paired(rows: WhaleChatMessage[], index: number) {
  return rows[index]?.role === 'assistant' && rows[index - 1]?.role === 'user'
}
export function batchStart(rows: WhaleChatMessage[], end: number) {
  let index = end
  let cost = 0
  while (index > 0 && cost < budget) cost += weight(rows[--index])
  return paired(rows, index) ? index - 1 : index
}

function batchEnd(rows: WhaleChatMessage[], start: number) {
  let index = start
  let cost = 0
  while (index < rows.length && cost < budget) cost += weight(rows[index++])
  return paired(rows, index) ? index + 1 : index
}

export type HistoryRange = { id: string; start: number; end?: number }
export function historyRange(id: string, rows: WhaleChatMessage[], focus?: number): HistoryRange {
  if (focus == null || focus < 0 || focus >= rows.length - 1) return { id, start: batchStart(rows, rows.length) }
  const end = Math.min(rows.length, focus + 4)
  const start = Math.min(focus, batchStart(rows, end))
  return { id, start: paired(rows, start) ? start - 1 : start, end: end === rows.length ? undefined : end }
}

/** Keep two overlapping batches when sliding either edge. */
export function pageHistory(id: string, rows: WhaleChatMessage[], start: number, end: number, older: boolean): HistoryRange {
  if (older) {
    start = batchStart(rows, start)
    let limit = start
    for (let i = 0; i < windowPages && limit < end; i++) limit = batchEnd(rows, limit)
    end = Math.min(limit, end)
  } else {
    end = batchEnd(rows, end)
    let limit = end
    for (let i = 0; i < windowPages && limit > start; i++) limit = batchStart(rows, limit)
    start = Math.max(limit, start)
  }
  return { id, start, end: end < rows.length ? end : undefined }
}
