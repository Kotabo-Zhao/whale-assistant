export function entrustChip(s: string) {
  const m = /^(brief|cancel|done|remind|undo|list)\|([0-9a-f]{8})\|([^|\n]+)$/.exec(s)
  if (!m) return null
  const prefix: Record<string,string> = { brief: '查看', cancel: '不再跟进', done: '完成', remind: '提醒' }
  const label = ['已办完','不再跟进','查看材料','撤销','查看待办','开启提醒'].includes(m[3]) ? m[3] : prefix[m[1]] + ' · ' + m[3]
  return { label, command: m[1] + ' ' + m[2] }
}
