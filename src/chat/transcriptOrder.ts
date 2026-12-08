/**
 * 对话列表的显示顺序。
 *
 * 已落下的消息保持发送顺序（数组顺序就是稳定序号）。
 * 仍在流式输出或尚未落定的助手行必须排在这些消息之后：
 * 用户在本轮还没结束时插话，后到的助手片段不能再冒到那条用户消息上面。
 * 不用 turnId 归组，避免早一轮的回复在落定或刷新时跳回新消息之前。
 */
export interface TranscriptItem<T = unknown> {
  id: string
  role: 'user' | 'assistant'
  /** 仍在流式输出或等待落定。为真时固定排在当前已落下的消息之后。 */
  open?: boolean
  message?: T
}

export function orderTranscript<T>(items: ReadonlyArray<TranscriptItem<T>>): TranscriptItem<T>[] {
  const settled: TranscriptItem<T>[] = []
  const open: TranscriptItem<T>[] = []
  for (const item of items) {
    if (item.role === 'assistant' && item.open) open.push(item)
    else settled.push(item)
  }
  if (open.length === 0) return settled
  return settled.concat(open)
}
