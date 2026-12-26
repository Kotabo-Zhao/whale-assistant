import { describe, expect, it } from 'vitest'
import { quickAction } from './quickAction'

describe('local destinations', () => {
  it.each([
    ['明天有什么安排？', 'agenda-tomorrow'], ['今天要做什么', 'agenda-today'],
    ['待办清单', 'assistant-todos'], ['my todos', 'assistant-todos'],
    ['打开我的日程', 'agenda'], ['帮我看看我的待办', 'assistant-todos'],
    ['有哪些事需要我确认', 'agenda-review'], ['哪些事需要我确认', 'agenda-review'],
    ['打开后台任务', 'assistant-workers'], ['查看任务进度', 'assistant-progress'],
    ['show my background tasks', 'assistant-workers'],
    ['打开我的资料库', 'assistant-memory'], ["Show tomorrow's schedule", 'agenda-tomorrow'],
  ])('opens %s only on an unambiguous match', (source, view) => {
    const action = quickAction(source, false)
    expect(action && 'view' in action ? action.view : undefined).toBe(view)
  })

  it.each([
    ['帮我打开随行控屏', 'guide'], ['打开提醒', 'remind'], ['新建一条笔记', 'note'],
    ['百词斩自动学习', 'study'], ['Open screen control', 'guide'],
    ['添加待办', 'todo'], ['帮我记个待办', 'todo'], ['new to-do', 'todo'],
    ['新建一项后台任务', 'task'], ['Start a background task', 'task'],
  ])('prepares an editor or setup for %s', (text, panel) => {
    expect(quickAction(text, false)).toMatchObject({ panel })
  })

  it.each([
    ['在阅读器里找目录', '阅读器', '目录'],
    ['请帮我打开「小蓝书」，找一下“设置”', '小蓝书', '设置'],
    ['打开地图找搜索。', '地图', '搜索'],
    ['Open Blue Reader and find Chapters', 'Blue Reader', 'Chapters'],
    ['Find Home in Maps', 'Maps', 'Home'],
  ])('keeps app names and UI labels in %s local', (source, app, label) => {
    expect(quickAction(source, false)).toMatchObject({ panel: 'guide', lookup: { app, label } })
  })

  it.each([
    '明天有什么安排，帮我重排一下', '他说“打开控屏”', '关闭控屏', '启动控屏然后购买礼物',
    '在阅读器里找目录然后点击', '在网上找阅读器', '打开阅读器找目录，再跳到第三页',
    '在文档里找到错别字', 'Find Search in Maps and click it', '打开地图点击搜索',
    '怎么打开控屏？', '今天我有什么安排，之后呢？', '打开我的笔记并做摘要', 'open notes and sort by time',
    '打开控屏\n打开日程', '请分析我的日程', '请帮我写一份明天的安排',
  ])('keeps %s as a chat prompt', text => expect(quickAction(text, false)).toBeUndefined())
})
