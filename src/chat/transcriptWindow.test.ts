import { expect, it } from 'vitest'
import { batchStart, historyRange, pageHistory } from './transcriptWindow'

const rows = Array.from({ length: 130 }, (_, i) => ({ role: 'assistant' as const, id: String(i), text: '## Title\n| a | b |' }))
it('bounds the first paint and leaves the full history intact', () => {
  expect(batchStart(rows, 130)).toBe(126)
  expect(batchStart(rows.map(row => ({ ...row, text: 'Hi' })), 130)).toBe(112)
  expect(rows).toHaveLength(130)
})
it('jumps straight to a search hit without mounting all newer messages', () => {
  expect(historyRange('a', rows, 1)).toEqual({ id: 'a', start: 1, end: 5 })
  expect(historyRange('a', rows, 129)).toEqual({ id: 'a', start: 126 })
})
it('preserves the user question at a page boundary and reaches the oldest row', () => {
  const paired = [{ role: 'user' as const, id: 'question', text: 'Hi' }, ...rows.slice(0,4)]
  expect(batchStart(paired, paired.length)).toBe(0)
  let pos = rows.length
  while (pos > 0) {
    const earlier = batchStart(rows, pos)
    expect(earlier).toBeLessThan(pos)
    pos = earlier
  }
  expect(pos).toBe(0)
})

it('keeps older and newer pages reachable while bounding mounted tables', () => {
  let range = historyRange('a', rows)
  const visited = new Set<string>()
  for (const older of [true, false]) {
    for (let step = 0; step < 50; step++) {
      const end = range.end ?? rows.length
      rows.slice(range.start, end).forEach(row => visited.add(row.id))
      expect(end - range.start).toBeLessThanOrEqual(12)
      if (older ? !range.start : end === rows.length) break
      const next = pageHistory('a', rows, range.start, end, older)
      if (older) expect(next.start).toBeLessThan(range.start)
      else expect(next.end ?? rows.length).toBeGreaterThan(end)
      expect(next.start).toBeLessThan(end)
      expect(next.end ?? rows.length).toBeGreaterThan(range.start)
      range = next
    }
    expect(older ? range.start === 0 : !range.end).toBe(true)
  }
  expect(visited.size).toBe(rows.length)
})
