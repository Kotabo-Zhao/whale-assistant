export type QuickTaskMode = 'quick' | 'report'
export type QuickTaskScope = 'status' | 'settings' | 'both'

export interface QuickTaskIntent {
  mode: QuickTaskMode
  scope: QuickTaskScope
  command: string
}

const DISALLOWED_CHARS_RE = /[\r\n"'“”‘’「」『』《》`（）()]/
const NEGATION_OR_META_RE =
  /(?:不要|不用|别|无需|不必|不是|不能|不会|不想|算了|如果|假如|假设|要是|万一|的话|怎么|如何|为什么|为啥|教我|解释|说明|介绍|原理|什么意思|教程|示例|举例)/
const UNSUPPORTED_ACTION_RE =
  /(?:打开|启动|关闭|开启|切换|修改|调整|调高|调低|设置成|设为|改成|闹钟|时钟|秒表|定时器|计时|提醒|日历|微信|短信|发给|发送|搜索|联网|网页|下载|删除|卸载|重启|清理|拍照|录音|翻译|写代码|写诗|总结|分析)/

const REPORT_SUFFIX_RE =
  /^(.*?)(?:[，,\s]*(?:并|且|并且|然后|顺便|再)?\s*(?:生成|写|做|出|保存|存档|留存)(?:一份|个|张)?(?:检查|体检|状态)?报告)$/

const POLITE_PREFIX_RE =
  /^(?:请|麻烦|可以|能不能|能|帮我|给我|替我|帮|来|我想|我要|帮忙)+/
const POLITE_SUFFIX_RE =
  /(?:一下|看看|瞧瞧|吗|呢|吧|啊|呀)+$/

const STATUS_EXACT_RE = new Set([
  '手机还剩多少电',
  '还剩多少电',
  '还有多少电',
  '电池还剩多少',
  '电池还有多少',
  '电量多少',
  '电量',
  '手机电量',
  '当前电量',
  '剩余电量',
  '电量和音量',
  '电量与音量',
  '音量和电量',
  '电量、充电状态和媒体音量',
  '手机状态',
  '设备状态',
  '设备体检',
  '手机体检',
  '做个设备体检',
  '做一次设备体检',
  '查电量',
  '查一下电量',
  '看看电量',
  '查看电量',
  '检查电量',
  '看看电量和音量',
  '查一下电量和音量',
  '检查电量和音量',
  '检查电量、充电状态和媒体音量',
  '看看手机状态',
  '查一下手机状态',
  '检查手机状态',
  '看看设备状态',
  '查一下设备状态',
  '检查设备状态',
  '看看设备体检',
  '检查设备体检',
])

const SETTINGS_EXACT_RE = new Set([
  '应用设置',
  '鲸鱼设置',
  '当前应用设置',
  '应用检查',
  '鲸鱼现在用的主题和语言',
  '鲸鱼现在的主题和语言',
  '当前主题和语言',
  '主题和语言',
  '风格、主题和语言',
  '应用风格、主题和语言',
  '应用主题和风格',
  '看看鲸鱼现在用的主题和语言',
  '查一下鲸鱼现在用的主题和语言',
  '看看当前应用设置',
  '查一下应用设置',
  '检查应用设置',
  '看看应用主题和语言',
  '查一下应用主题和风格',
  '检查应用风格、主题和语言',
  '看看应用检查',
])

const BOTH_EXACT_RE = new Set([
  '电量和应用设置',
  '电量和鲸鱼设置',
  '手机电量和鲸鱼设置',
  '手机电量和应用设置',
  '电量和主题语言',
  '电量和主题、语言',
  '设备状态和应用设置',
  '设备体检和应用检查',
  '查电量和应用设置',
  '查一下电量和应用设置',
  '看看电量和应用设置',
  '检查电量和应用设置',
  '查一下手机电量和鲸鱼设置',
  '检查电量和主题语言',
  '检查电量和主题、语言',
  '检查设备状态和应用设置',
  '看看电量和主题语言',
])

const LEADING_VERB_RE =
  /^(?:查一下|查一查|查下|查查|查看|查|看一下|看一看|看下|看看|看|检查一下|检查下|检查|测一下|测下|测|做个|做一次)\s*/

const STATUS_ATOM_RE =
  /^(?:(?:我(?:的)?|这台)?(?:现在|当前|目前)?(?:的)?(?:手机|设备)?(?:的)?(?:(?:剩余)?电量|电池|充电状态|媒体音量|手机音量|音量|手机状态|设备状态|设备体检|手机体检)(?:还有多少|还剩多少|是多少|多少)?|(?:我(?:的)?|这台)?(?:现在|当前|目前)?(?:的)?(?:手机|设备)?(?:还剩多少电|还有多少电|还剩多少电量|还有多少电量))$/

const SETTINGS_ATOM_RE =
  /^(?:(?:现在|当前|目前)?(?:的)?(?:鲸鱼(?:现在|当前)?(?:用的)?|应用)(?:的)?(?:设置|检查|风格|主题|语言)|(?:现在|当前|目前)(?:的)?(?:应用设置|鲸鱼设置|应用检查|风格|主题|语言)|(?:(?:现在|当前|目前)?(?:的)?(?:鲸鱼(?:现在|当前)?(?:用的)?|应用)(?:的)?)?(?:风格|主题|语言)(?:[、,，和与及跟]?(?:风格|主题|语言))+)$/

function normalizePhrase(text: string): string {
  let s = text.trim()
  s = s.replace(POLITE_PREFIX_RE, '').trim()
  s = s.replace(POLITE_SUFFIX_RE, '').trim()
  s = s.replace(/^(?:查一下|查一查|看看|看一看|检查一下|检查|查看|做个|做一次)\s*/, match => {
    const verb = match.trim()
    if (verb === '做个' || verb === '做一次') return '做个'
    return verb
  })
  return s.trim()
}

function stripLeadingVerbAndModifiers(text: string): string {
  let s = text.trim()
  s = s.replace(POLITE_PREFIX_RE, '').trim()
  s = s.replace(POLITE_SUFFIX_RE, '').trim()
  s = s.replace(LEADING_VERB_RE, '').trim()
  s = s.replace(POLITE_SUFFIX_RE, '').trim()
  return s
}

function classifyCompositional(core: string): QuickTaskScope | null {
  const body = stripLeadingVerbAndModifiers(core)
  if (!body) return null
  const parts = body.split(/\s*(?:[、,，]|和|与|及|跟)\s*/).map(p => p.trim()).filter(Boolean)
  if (parts.length === 0) return null
  let hasStatus = false
  let hasSettings = false
  for (const part of parts) {
    if (STATUS_ATOM_RE.test(part)) {
      hasStatus = true
    } else if (SETTINGS_ATOM_RE.test(part)) {
      hasSettings = true
    } else {
      return null
    }
  }
  if (hasStatus && hasSettings) return 'both'
  if (hasStatus) return 'status'
  if (hasSettings) return 'settings'
  return null
}

function classifyCore(core: string): QuickTaskScope | null {
  const candidates = [core.trim(), normalizePhrase(core)]
  for (const c of candidates) {
    if (!c) continue
    if (BOTH_EXACT_RE.has(c)) return 'both'
    if (STATUS_EXACT_RE.has(c)) return 'status'
    if (SETTINGS_EXACT_RE.has(c)) return 'settings'
  }
  return classifyCompositional(core)
}

export function matchQuickTaskIntent(raw: string): QuickTaskIntent | null {
  const trimmed = raw.trim()
  if (!trimmed || trimmed.length > 60) return null
  if (trimmed.startsWith('/') || trimmed.startsWith('／')) return null
  if (DISALLOWED_CHARS_RE.test(trimmed)) return null
  if (NEGATION_OR_META_RE.test(trimmed)) return null
  if (UNSUPPORTED_ACTION_RE.test(trimmed)) return null

  const noPunct = trimmed.replace(/[？?。！!]+$/, '').trim()
  if (!noPunct) return null

  let mode: QuickTaskMode = 'quick'
  let core = noPunct

  const reportMatch = REPORT_SUFFIX_RE.exec(noPunct)
  if (reportMatch) {
    const head = reportMatch[1].trim()
    if (!head) return null
    mode = 'report'
    core = head
  }

  const scope = classifyCore(core)
  if (!scope) return null

  let target: string = scope
  if (mode === 'quick' && scope === 'status') {
    const hasBattery = /(?:电|电池|充电)/.test(core)
    const hasVolume = /音量/.test(core)
    const hasGeneralStatus = /(?:手机状态|设备状态|设备体检|手机体检)/.test(core)
    if (!hasGeneralStatus && hasBattery && !hasVolume) {
      target = 'battery'
    } else if (!hasGeneralStatus && hasVolume && !hasBattery) {
      target = 'volume'
    }
  }
  const marker = `~${mode}:${target}`
  return {
    mode,
    scope,
    command: `/execute Daily ${marker}`,
  }
}