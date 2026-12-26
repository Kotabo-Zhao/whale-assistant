import type { AppView } from '../ui/appNavigation'
import { studyRequest } from './studyRequest'
import { guideRequest, type GuideRequest } from './guideRequest'

export type QuickPanel = 'remind' | 'note' | 'todo' | 'guide' | 'study' | 'routine' | 'task'
type Destination = { view: AppView; title: string } | { panel: QuickPanel; title: string; lookup?: GuideRequest }

/** Only a complete request to open a local page or editor is a shortcut.
 * Attachments, quoted prose, questions for a model and compound commands stay in chat. */
export function quickAction(raw: string, en: boolean): Destination | undefined {
  if (raw.length > 80 || /[\r\n]/.test(raw)) return
  const q = raw.trim().toLowerCase().replace(/[。？！?!]+$/u, '').replace(/\s+/gu, ' ')
  if (studyRequest(q)) return { panel: 'study', title: en ? 'Baicizhan' : '百词斩背词' }
  const lookup = guideRequest(raw)
  if (lookup) return { panel: 'guide', lookup,
    title: en ? 'Find “' + lookup.label + '” in ' + lookup.app : '打开' + lookup.app + '找「' + lookup.label + '」' }
  const zh = q.replace(/\s/gu, '').replace(/^(?:请)?(?:帮我)?/, '')
  if (/^(?:打开|进入|启动|开启|开始)?(?:随行助手|随行控屏|控屏|屏幕控制)$/.test(zh) || /^(?:open |start )?screen control$/.test(q)) {
    return { panel: 'guide', title: en ? 'Screen control' : '随行控屏' }
  }
  if (/^(?:打开|创建|添加|新建)(?:一个|一条)?提醒$/.test(zh) || /^(?:add|new) (?:a )?reminder$/.test(q)) {
    return { panel: 'remind', title: en ? 'New reminder' : '新建提醒' }
  }
  if (/^(?:打开|新建|添加)?(?:随手记|记一笔|记个笔记)$|^(?:新建|添加)(?:一条)?笔记$/.test(zh) || /^(?:quick|new) note$/.test(q)) {
    return { panel: 'note', title: en ? 'Quick note' : '随手记' }
  }
  if (/^(?:查看|打开|看下|看看|查一下)?(?:我)?(今天|明天)(?:我)?(?:的|有啥|有什么|有哪些|有什么要做的)?(?:安排|日程|提醒)$|^(今天|明天)(?:我)?(?:要做什么|有什么事)$/.test(zh)
    || /^(?:show |open )?(?:my )?(?:schedule (?:for )?(?:today|tomorrow)|(?:today|tomorrow)'s schedule)$/.test(q)) {
    const next = /明天|tomorrow/.test(q)
    return { view: next ? 'agenda-tomorrow' : 'agenda-today', title: next ? (en ? 'Tomorrow' : '明天的安排') : (en ? 'Today' : '今天的安排') }
  }
  if (/^(?:(?:有)?哪些事(?:情)?(?:需要|等)我(?:决定|确认)|查看待确认(?:事项)?|有什么(?:事)?(?:等|需要)我确认)$/.test(zh)) {
    return { view: 'agenda-review', title: en ? 'Needs review' : '等你决定' }
  }
  if (/^(?:打开|查看|看看)(?:我的|全部)?(?:安排|日程|提醒列表)$/.test(zh) || /^(?:open|show) (?:my )?schedule$/.test(q)) {
    return { view: 'agenda', title: en ? 'Schedule' : '全部安排' }
  }
  if (/^(?:新建|添加|新增|加|记)(?:一?[个条项])?待办(?:事项)?$/.test(zh) || /^(?:new|add) (?:a )?to[- ]?do$/.test(q)) {
    return { panel: 'todo', title: en ? 'New to-do' : '添加待办' }
  }
  if (/^(?:打开|查看|看看)?(?:我的|全部)?待办(?:清单|事项|列表)?$/.test(zh) || /^(?:(?:show|open) )?(?:my )?to[- ]?dos?(?: list)?$/.test(q)) {
    return { view: 'assistant-todos', title: en ? 'To do' : '我的待办' }
  }
  if (/^(?:新建|添加|发起)(?:一个|一项)?后台任务$/.test(zh) || /^(?:new|start|create) (?:a )?background task$/.test(q)) {
    return { panel: 'task', title: en ? 'New task' : '新建后台任务' }
  }
  if (/^(?:open|show) (?:my )?background tasks$/.test(q)) return { view: 'assistant-workers', title: 'Background tasks' }
  if (/^(?:打开|查看|看看)(?:我的|全部)?(?:进展|任务进度|委托进展|后台任务)$/.test(zh)) {
    if (zh.endsWith('后台任务')) return { view: 'assistant-workers', title: en ? 'Background tasks' : '后台任务' }
    return { view: 'assistant-progress', title: en ? 'Progress' : '委托进展' }
  }
  if (/^(?:打开|查看|看看)(?:我的)?(?:资料库|记忆资料|笔记)$/.test(zh) || /^open (?:my )?(?:library|notes)$/.test(q)) {
    return { view: 'assistant-memory', title: en ? 'Library' : '记忆资料' }
  }
}
