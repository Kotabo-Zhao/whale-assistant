import { dayStart } from './daybook'

export type LocalDraft =
  | { panel: 'note'; title: string }
  | { panel: 'todo'; title: string }
  | { panel: 'remind'; title: string; at: number; repeat?: 'daily' | 'weekly'; offsetMs?: number }

const cn = ['零','一','二','三','四','五','六','七','八','九']
function number(raw: string) {
  if (raw === '两') return 2
  if (/^零[一二三四五六七八九]$/.test(raw)) return cn.indexOf(raw[1])
  if (/^\d+$/.test(raw)) return Number(raw)
  const [tens, units, ...extra] = raw.split('十')
  if (extra.length || tens.length > 1 || units?.length > 1) return NaN
  if (!raw.includes('十')) return cn.indexOf(tens)
  return (tens ? cn.indexOf(tens) : 1) * 10 + (units ? cn.indexOf(units) : 0)
}

// A local save has just one literal title. Leave any extra instruction or reference
// to the conversation intact for the assistant instead of splitting it here.
function needsConversation(title: string, note = false) {
  if (/然后|并且|顺便|另外|同时|接着|(?:还|再|也|并)帮|提醒我|[，,；;。\n]\s*(?:请|麻烦|帮我|给我|再|也|把)|\b(?:then|also|remind me)\b/iu.test(title)) return true
  // A title that refers to another record needs its context resolved before it can be saved.
  if (/(?:上次|上回|之前|刚才|最近|你说|提到|说过|列出|说的|那份|这份|清单[里中]|[里中]的|我的(?:偏好|习惯)|按(?:我|照|原来)|根据|结合)|(?:需要|要|该|应当|负责|建议|剩下|没做|提及|提过|列的|安排的)[^，。！？]{0,12}的(?:[^，。！？]+)$/u.test(title)) return true
  if (/\b(?:from|in|based on|according to) (?:the |my |our |that |your )?(?:notes?|list|file|document|meeting|agenda|report|conversation)\b|\bwhat (?:we|you|I)\b/iu.test(title)) return true
  if (note && /(?:以后|今后|我(?:的|平时|一般|更|比较)?)(?:.{0,16})(?:偏好|习惯|喜欢|优先)/u.test(title)) return true
  if (!note && /[；;。！!]\s*\S|\.\s+\S/u.test(title)) return true
  return /^(?:这|那)(?:个|件事|项|条)|^(?:刚才|上面|刚刚|前面)(?:的|说的|那|这)|^(?:about )?(?:this|that|it|the (?:first|second|last) one)[.。!！]?$/iu.test(title.trim())
}

// A bare field needs a value ("寄件的地址"). A task can name the same field
// as its object ("核对寄件的地址"). Explicit sources still go through needsConversation.
function needsTodoLookup(command: string, title: string) {
  if (command.startsWith('把')) {
    const field = /的(?:具体|相关|所有|全部|详细|主要|几个|那些|那几项|那份|[一二三四五六七八九十\d]+[份项件条个])?(?:地点|地址|时间|日期|清单|细节|信息|事项|任务|资料|要点|联系方式|注意事项|决定|安排|步骤|分工|要求|结论)/u.exec(title)
    if (!field) return false
    // Match the whole qualifier: 确认后的时间 refers back, 确认后天的时间 is a task.
    const beforeField = title.slice(0, field.index).trim()
    const object = /^(?:核对|核实|确认|检查|复核|更新|修改|整理|填写|补充|记录|打印|发送|准备)\s*(.+)$/u.exec(beforeField)?.[1]
    return !object || object.startsWith('从') || /^(?:过|好|完|出|出来|完成|无误)?(?:后|了)?$/u.test(object)
  }
  if (/^add /i.test(command) && /\b(?:details?|action items?|time|location|address|instructions|assignments?) (?:for|of|from)\b/i.test(title)) {
    return /\bfrom\b/i.test(title) || !/^(?:check|double[- ]check|verify|confirm|review|update|change|organize|record|print|send|prepare)\s+/i.test(title)
  }
  return false
}

/** Drafts only. Unclear time, missing title or multi-step requests stay in the conversation. */
export function localDraft(text: string, now: number): LocalDraft | null {
  const source = text.trim()
  if (!source || source.length > 4100) return null
  const note = source.match(/^(?:(?:请)?(?:帮我)?(?:随手记|记一笔|记个笔记|记下这段|记一下)(?:[：:，,\s]+|(?=\S))|(?:note|take a note)[:\s]+)([\s\S]+)$/i)
  if (note?.[1].trim() && note[1].trim().length <= 4000) {
    if (needsConversation(note[1], true)) return null
    return { panel: 'note', title: note[1].trim() }
  }
  if (source.length > 256 || /[?？\r\n]|如果|是否|取消|改为|改成|不要/.test(source)) return null
  // Only a complete command creates a preview. Asking about a list or requesting a
  // reminder must not silently turn into an untimed item.
  const command = source.replace(/^(?:请)?(?:帮我)?/, '')
  const todo = command.match(/^(?:待办[：:\s]+|(?:添加|新增|新建|记|加)(?:一?[个条项])?待办(?:事项)?[：:，,\s]*|(?:add (?:a )?)?to-?do[:\s]+)(.+)$/i)
    ?? command.match(/^把(.+?)(?:加入|加到|记到|放到)(?:我的)?待办(?:事项|清单)?[。！!]?$/)
    ?? command.match(/^add (.+) to (?:my |the )?to[- ]?do list$/i)
  if (todo) {
    const title = todo[1].trim()
    if (!title || title.length > 140 || needsConversation(title) || /^(?:清单|列表|事项|[：:，,]+)$|再提醒|并提醒|之后帮|怎么办|有哪些|怎么做|如何|^list\b/i.test(title)) return null
    if (needsTodoLookup(command, title)) return null
    return { panel: 'todo', title }
  }
  const english = source.match(/^remind me in (\d{1,3}) (minutes?|hours?) (?:to )?(.+)$/i)
  if (english) {
    const [, amount, unit, body] = english
    const title = body.trim()
    const minutes = Number(amount) * (/^h/i.test(unit) ? 60 : 1)
    if (!title || title.length > 200 || !minutes || minutes > 43200 || needsConversation(title) || /\band\b/i.test(title)) return null
    return { panel: 'remind', title, at: now + minutes * 60_000, offsetMs: minutes * 60_000 }
  }
  const match = source.replace(/^(?:请)?(?:帮我)?/, '')
    .replace(/^(?<prefix>提醒我)?\s*半个?小时后/, '$<prefix>30分钟后')
    .replace(/^(?<prefix>提醒我)?\s*一刻钟后/, '$<prefix>15分钟后')
    .match(/^(提醒我)?\s*(?:(\d{1,3}|[一二两三四五六七八九十]{1,3})\s*(分钟|个?半小时|个?小时(?:\s*(?:\d{1,2}|[一二两三四五六七八九十]{1,3})\s*分钟)?)\s*后|(今天|明天|后天|每天|明早|今晚|明晚|(?:每|下|本)?(?:周|星期)[一二三四五六日天])?\s*(上午|下午|早上|晚上|中午|凌晨)?\s*(\d{1,2}|[一二两三四五六七八九十]{1,3})(?:点(半|一刻|三刻|零[一二三四五六七八九]分|[一二三四五六七八九十]{1,3}分|[0-5]?\d分?)?|[:：]([0-5]\d)))\s*[，, ]*(提醒我)?\s*(.+)$/)
  if (!match || !!match[1] === !!match[9]) return null
  const [, , amount, unit, day, period, hour, minute, digits, , body] = match
  const title = body.trim()
  if (!title || title.length > 200 || needsConversation(title) || /^(?:\d+分?|[零一二三四五六七八九十]+分|分钟?后|[:：])/u.test(title)) return null
  if (amount) {
    const value = number(amount)
    if (!Number.isFinite(value) || value < 1 || value > 720) return null
    const tail = unit.split('小时')[1]?.replace(/分钟$/, '').trim()
    const extra = unit.includes('半') ? 30 : tail ? number(tail) : 0
    const minutes = unit === '分钟' ? value : value * 60 + extra
    if (!Number.isInteger(extra) || extra < 0 || extra > 59 || minutes > 43200) return null
    return { panel: 'remind', title, at: now + minutes * 60_000, offsetMs: minutes * 60_000 }
  }
  let h = number(hour)
  const m = minute === '半' ? 30 : minute === '一刻' ? 15 : minute === '三刻' ? 45
    : number(digits || minute?.replace('分', '') || '0')
  if (!Number.isInteger(h) || h < 0 || h > 23 || !Number.isInteger(m) || m < 0 || m > 59) return null
  if (day && ['明早','今晚','明晚'].includes(day) && period) return null
  const part = period || (day === '明早' ? '早上' : day === '今晚' || day === '明晚' ? '晚上' : '')
  if (part === '下午' || part === '晚上' || part === '中午') {
    if (h < 1 || h > 12 || (part === '晚上' && h === 12) ||
      (part === '中午' && ![11, 12, 1].includes(h))) return null
    if (h !== 12 && !(part === '中午' && h === 11)) h += 12
  } else if (part) {
    if (h > 12 || (h === 12 && part !== '凌晨')) return null
    if (h === 12) h = 0
  }
  const weekday = day?.match(/(?:周|星期)([一二三四五六日天])$/)?.[1]
  let days = day === '后天' ? 2 : day?.startsWith('明') ? 1 : 0
  if (weekday) {
    const iso = '一二三四五六日'.indexOf(weekday === '天' ? '日' : weekday) + 1
    days = iso - (new Date(now).getDay() || 7)
    if (day.startsWith('下') || (days < 0 && !day.startsWith('本'))) days += 7
  }
  const date = new Date(dayStart(now, days))
  date.setHours(h, m, 0, 0)
  const repeat = day === '每天' ? 'daily' : weekday && day.startsWith('每') ? 'weekly' : undefined
  if (date.getTime() <= now) {
    if (!repeat) return null
    date.setDate(date.getDate() + (repeat === 'weekly' ? 7 : 1))
  }
  if (date.getHours() !== h || date.getMinutes() !== m) return null
  return { panel: 'remind', at: date.getTime(), title, repeat }
}
