import { describe, expect, it } from 'vitest'
import { quickAction } from './quickAction'

describe('local destinations', () => {
  it.each([
    ['明天有什么安排？', 'agenda-tomorrow'], ['今天要做什么', 'agenda-today'],
    ['打开我的日程', 'agenda'], ['帮我看看我的待办', 'assistant-todos'],
    ['有哪些事需要我确认', 'agenda-review'], ['哪些事需要我确认', 'agenda-review'],
    ['打开后台任务', 'assistant-workers'], ['查看任务进度', 'assistant-progress'],
    ['打开我的资料库', 'assistant-memory'], ["Show tomorrow's schedule", 'agenda-tomorrow'],
  ])('opens %s only on an unambiguous match', (source, view) => {
    const action = quickAction(source, false)
    expect(action && 'view' in action ? action.view : undefined).toBe(view)
  })

  it.each([
    ['帮我打开随行控屏', 'guide'], ['打开提醒', 'remind'], ['新建一条笔记', 'note'],
    ['百词斩自动学习', 'study'], ['Open screen control', 'guide'],
  ])('prepares an editor or setup for %s', (text, panel) => {
    expect(quickAction(text, false)).toMatchObject({ panel })
  })

  it.each([
    '明天有什么安排，帮我重排一下', '他说“打开控屏”', '关闭控屏', '启动控屏然后购买礼物',
    '怎么打开控屏？', '今天我有什么安排，之后呢？', '打开我的笔记并做摘要', 'open notes and sort by time',
    '打开控屏\n打开日程', '请分析我的日程', '请帮我写一份明天的安排',
  ])('keeps %s as a chat prompt', text => expect(quickAction(text, false)).toBeUndefined())
})
