import { describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { createReminder, localInput, organize, parseDayBook, relativeTime } from './daybook'
import { localDraft } from './localDraft'
import { saveLocal } from './localSave'

const now = new Date(2026, 11, 31, 10, 25).getTime()
const tomorrow = (hour: number, minute: number) => new Date(2027, 0, 1, hour, minute).getTime()

describe('local assistant drafts', () => {
  it.each([
    '待办：买牛奶', '待办 买牛奶', '帮我加个待办买牛奶', '添加一条待办 买牛奶', '请把买牛奶加到我的待办清单。',
    '把买牛奶加入待办', 'todo 买牛奶', 'add a to-do: 买牛奶', 'Add 买牛奶 to my to-do list',
  ])('previews an untimed local to-do for %s', request => {
    expect(localDraft(request, now)).toEqual({ panel: 'todo', title: '买牛奶' })
  })

  it.each([
    ['待办：核对寄件的地址', '核对寄件的地址'],
    ['把核对寄件的地址加到待办', '核对寄件的地址'],
    ['把确认后天的时间放到待办', '确认后天的时间'],
    ['请帮我把确认交接的地点和时间加入我的待办清单。', '确认交接的地点和时间'],
    ['把整理试点的具体分工记到待办', '整理试点的具体分工'],
    ['Todo: verify the address for shipping', 'verify the address for shipping'],
    ['Add verify the address for shipping to my to-do list', 'verify the address for shipping'],
    ['Add Check the details of the handoff to the todo list', 'Check the details of the handoff'],
    ['Add a to-do: confirm the time of the call', 'confirm the time of the call'],
  ])('keeps an explicit action as the entire to-do title: %s', (request, title) => {
    expect(localDraft(request, now)).toEqual({ panel: 'todo', title })
  })

  it.each([
    '把寄件的地址加到待办',
    '把核对的地址加入待办',
    '把核对过的地址加入待办',
    '把确认后的时间放到待办',
    '把整理出来的清单加到待办',
    '把核对无误的地址加到待办',
    '把核对从邮件里提取的地址加到待办',
    '把核对上次例会的时间加入待办',
    '把确认交接的地点和时间并提醒我加入待办',
    'Add the address for shipping to my to-do list',
    'Add the time of the call to my to-do list',
    'Add review the details from my notes to my to-do list',
    'Add check the details from the handoff to my to-do list',
    'Add check the details of the handoff and then call Sam to my to-do list',
  ])('still defers unresolved references and extra instructions: %s', request => {
    expect(localDraft(request, now)).toBeNull()
  })

  it.each([
    '添加待办', '打开待办清单', '把牛奶加入待办然后告诉我', '我可以添加待办吗？', '待办 有哪些',
    '新增待办 买牛奶并提醒我', '添加待办清单', 'todo list', 'to-do how does this work?',
    'Add eggs to my to-do list and remind me at 6', '待办：' + '买'.repeat(141),
  ])('never turns %s into a one-tap save', request => expect(localDraft(request, now)).toBeNull())

  it('recognizes spaces around the time unit without editing the reminder body', () => {
    const title = '复习百词斩里今天的 15 个错词'
    for (const duration of ['15分钟后', '15 分钟后', '15　分钟 后']) {
      expect(localDraft(duration + '提醒我' + title, now)).toEqual({ panel: 'remind', title, at: now + 900_000, offsetMs: 900_000 })
    }
    expect(localDraft('15 分钟后提醒我复习然后打开百词斩', now)).toBeNull()
  })

  it.each([
    '明天三点提醒我开会，顺便帮我查路线',
    '明早八点提醒我喝水，同时记录今天的体重',
    '半小时后提醒我出门，帮我看看电量',
    '一小时后提醒我出发。再查一下路况',
    '新增待办 买火车票，另外查一下车次',
    '待办：去取书；把明天的提醒列给我',
    '记一下周五订票，也帮我看一下明天的安排',
    '记一下滤芯型号，明早八点提醒我下单',
    'Note: order filters, also check my calendar',
    'Add a to-do: get milk and then check the weather',
    'Remind me in 30 minutes to leave. Check traffic first.',
    '记一下刚才说的地址',
    '明早八点提醒我这件事',
    '把那个加入待办',
    '把青芜出差要带的报销材料加到待办。',
    '把青芜出差交接的地点和时间加到待办。',
    '把例会的三项决定加入待办',
    '把试点的具体分工加入我的待办',
    'Add the details of the handoff to my to-do list',
    '把上次例会里我负责的几件事加入待办',
    '把你刚才列的事项加到我的待办',
    '把方案中提到的设备加到待办',
    '记一下我以后订票的偏好',
    '明天八点提醒我带上清单里的东西',
    'Add the items from my notes to my to-do list',
    'Add what we discussed yesterday to my to-do list',
    'Remind me in 20 minutes about that',
  ])('sends all parts of a compound request to the assistant: %s', request => {
    expect(localDraft(request, now)).toBeNull()
  })

  it.each([
    ['两小时后提醒我带伞、钥匙和电脑', '带伞、钥匙和电脑'],
    ['记一下：收件地址是湖滨路 15 号，三楼东侧', '收件地址是湖滨路 15 号，三楼东侧'],
    ['待办：买牛奶和面包', '买牛奶和面包'],
    ['把买新的水杯加到待办', '买新的水杯'],
    ['Note: Sam and Jo, table for two', 'Sam and Jo, table for two'],
  ])('keeps a single item intact: %s', (request, title) => {
    expect(localDraft(request, now)?.title).toBe(title)
  })

  it.each([
    ['15 分钟后提醒我出发', 15],
    ['提醒我 2 小时后出发', 120],
    ['半小时后提醒我出发', 30],
    ['提醒我半个小时后出发', 30],
    ['一刻钟后提醒我出发', 15],
    ['请帮我二十五分钟后提醒我出发', 25],
    ['提醒我两个小时后出发', 120],
    ['一个半小时后提醒我出发', 90],
    ['提醒我两小时二十五分钟后出发', 145],
    ['1 小时 5 分钟后提醒我出发', 65],
    ['Remind me in 2 hours to 出发', 120],
    ['remind me in 1 minute 出发', 1],
  ] as const)('prepares a relative time for %s', (request, minutes) => {
    expect(localDraft(request, now)).toEqual({ panel: 'remind', title: '出发', at: now + minutes * 60_000, offsetMs: minutes * 60_000 })
  })

  it.each([
    ['明天下午三点二十五分提醒我带伞', 15, 25],
    ['提醒我明早九点零五分带伞', 9, 5],
    ['明天中午十二点一刻，提醒我带伞', 12, 15],
    ['明晚八点三刻提醒我带伞', 20, 45],
    ['提醒我明天凌晨十二点半带伞', 0, 30],
    ['明天16：35提醒我带伞', 16, 35],
  ] as const)('resolves a local calendar date for %s', (request, hour, min) => {
    expect(localDraft(request, now)).toMatchObject({ panel: 'remind', title: '带伞', at: tomorrow(hour, min) })
  })

  it('advances a daily reminder but never rolls an expired one-off silently into tomorrow', () => {
    expect(localDraft('每天早上九点提醒我喝水', now)).toMatchObject({ repeat: 'daily', at: tomorrow(9, 0) })
    expect(localDraft('今天早上九点提醒我喝水', now)).toBeNull()
    expect(localDraft('请帮我记一下：地铁口见' + '\n带好相机', now)).toEqual({ panel: 'note', title: '地铁口见\n带好相机' })
  })

  it('uses local ISO weeks, including calendar rollovers and Sundays', () => {
    expect(localDraft('每周五下午三点提醒我整理笔记', now)).toMatchObject({ repeat: 'weekly', at: tomorrow(15, 0), title: '整理笔记' })
    expect(localDraft('提醒我每星期天早上九点带伞', now)).toMatchObject({ repeat: 'weekly', at: new Date(2027, 0, 3, 9).getTime() })
    expect(localDraft('每周四上午九点提醒我跑步', now)).toMatchObject({ repeat: 'weekly', at: new Date(2027, 0, 7, 9).getTime() })
    expect(localDraft('下周五下午三点提醒我写报告', now)).toMatchObject({ at: new Date(2027, 0, 8, 15).getTime(), repeat: undefined })
    expect(localDraft('本周三下午三点提醒我写报告', now)).toBeNull()
    expect(localDraft('一小时六十分钟后提醒我出发', now)).toBeNull()
  })

  it.each([
    '提醒我9点74分订票', '明天25点提醒我出发', '提醒我明天中午七点吃饭', '明天09:65提醒我去学校',
    '0分钟后提醒我下楼', '取消明天八点提醒我取件', '明天早上七点提醒我开会，然后给同事发消息',
    '记一下七点提醒我开会', '如果下雨明天九点提醒我带伞', '明天九点开会', '明天上午提醒我', '提醒我明天九点',
    'remind me in 0 minutes to do it', 'remind me in 15 minutes to pack and call the clinic',
  ])('leaves unclear or compound requests to the conversation: %s', request => {
    expect(localDraft(request, now)).toBeNull()
  })
})

describe('the personal agenda', () => {
  it('keeps the next appointment distinct from higher priority decisions and history', () => {
    const at = now + 60_000
    const book = parseDayBook({
      reminders: [{ id: 'r', title: ' Bring an umbrella ', at }, { id: 'r', title: 'Duplicate', at },
        { id: 'old', title: 'Earlier', at: now - 60, state: 'delivered' }],
      tasks: [{ id: 't', title: 'Closed', state: 'done' }], routines: [],
      errands: [{ id: 'e', title: 'Confirm', state: 'approval' }],
      updates: [{ id: 'u', title: 'News', at: now }],
      notifications: 'READY',
    })
    const original = [...book.entries]
    const plan = organize(book, now)
    expect(book.issues).toEqual([])
    expect(book.entries).toEqual(original)
    expect(plan.all.map(row => row.id)).toEqual(['e', 'r', 'u'])
    expect(plan.decisions.map(row => row.id)).toEqual(['e'])
    expect(plan.next?.title).toBe('Bring an umbrella')
    expect(plan.today).toEqual([plan.next])
  })

  it('puts incomplete sources in issues, preserving the readable ones', () => {
    const book = parseDayBook({ reminders: [null, { id: 'r', title: 'Read' }], tasks: 'bad' })
    expect(book.issues).toContain('reminders')
    expect(book.issues).toContain('tasks')
    expect(book.entries).toHaveLength(1)
    expect(book.notifications).toBe('UNAVAILABLE')
  })

  it('validates local dates before writing and maps Sunday to ISO weekday 7', () => {
    expect(createReminder(' Test ', '2027-01-03T15:10', 'weekly', now))
      .toEqual({ text: 'Test', operation: 'recurringAdd', hour: 15, minute: 10, weekday: 7 })
    expect(createReminder('Test', '2027-02-30T12:00', 'once', now)).toBeNull()
    expect(createReminder('Test', localInput(now), 'once', now)).toBeNull()
    expect(createReminder('Test', localInput(tomorrow(9, 5)), 'once', now)?.at).toBe(tomorrow(9, 5))
    expect(relativeTime(tomorrow(9, 5), now, false)).toBe('明天 09:05')
  })

  it('preserves the full relative interval across a minute boundary and respects manual edits', () => {
    const start = now + 58_000
    const draft = localDraft('一分钟后提醒我出发', start)
    if (draft?.panel !== 'remind') throw new Error('expected a reminder')
    expect(createReminder(draft.title, localInput(draft.at), 'once', start, draft.at)?.at).toBe(start + 60_000)
    const changed = localInput(now + 120_000)
    expect(createReminder(draft.title, changed, 'once', start, draft.at)?.at).toBe(now + 120_000)
    expect(createReminder(draft.title, localInput(draft.at), 'once', draft.at, draft.at)).toBeNull()
  })

  it('does not duplicate a write after losing its acknowledgement', async () => {
    const companionDashboard = vi.fn().mockRejectedValue(new Error('transport closed'))
    const bridge = { companionDashboard } as unknown as RuntimeBridge
    const ack = await saveLocal(bridge, { operation: 'reminderAdd' }, 'saved', false)
    expect(companionDashboard).toHaveBeenCalledTimes(1)
    expect(ack.ok).toBe(false)
    expect(ack.text).toContain('核对')
  })
})
