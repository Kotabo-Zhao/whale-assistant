export type GuideRequest = { app: string; label: string }
export type LaunchTarget = { packageName: string; label: string }

const find = /^(?:请|麻烦)?(?:你)?(?:帮我|给我)?(?:在|去)(.+?)(?:里面|里|中)(?:帮我|给我)?(?:找到|找一下|找找|找|指出|标出|定位)(.+)$/u
const launch = /^(?:请|麻烦)?(?:你)?(?:帮我|给我)?(?:打开|进入|启动)(.+?)(?:[，, ]+)?(?:帮我|给我)?(?:找到|找一下|找找|找|指出|标出|定位)(.+)$/u
const inEnglish = /^(?:please )?(?:find|highlight|point to) (.+?) in (.+)$/iu
const openEnglish = /^(?:please )?open (.+?)(?: and |, | )(?:find|highlight|point to) (.+)$/iu
const compound = /然后|并且|同时|接着|之后|以后|再(?:帮我|点|按|打|搜|滑|翻|发|跳)|如果|不要|别点|并(?:帮|点|打|发|下|安)|[，,；;。?!？！：:/\\@#]|\b(?:and|then|after|until|before|with|if|also)\b/iu
const unwrap = (s: string) => s.trim().replace(/^(?:「([^「」]+)」|“([^“”]+)”|"([^"]+)")$/u, '$1$2$3').trim()

/** Parse a request for a visual location, never an instruction to tap.
 * Resolve app identities against the user's current Android choices on submission. */
export function guideRequest(raw: string): GuideRequest | undefined {
  if (raw.length > 100 || /[\p{Cc}\p{Cf}]/u.test(raw)) return
  const text = raw.trim().replace(/[。！!.]+$/u, '').replace(/\s+/gu, ' ')
  const direct = find.exec(text) ?? launch.exec(text) ?? openEnglish.exec(text)
  const reversed = direct ? null : inEnglish.exec(text)
  if (!direct && !reversed) return
  const app = unwrap(direct?.[1] ?? reversed?.[2] ?? '')
  const label = unwrap(direct?.[2] ?? reversed?.[1] ?? '')
  if (!app || app.length > 40 || !label || label.length > 40 || compound.test(app) || compound.test(label)) return
  if (/[「」“”"]/.test(app + label) || /^(?:网上|网|浏览器网页|网页|文件|这|那|文档|表格|资料|手机|书|图片|图|聊天记录)$/u.test(app)) return
  return { app, label }
}

export function launchTargets(value: unknown): LaunchTarget[] {
  return Array.isArray(value) ? value.filter((app: unknown): app is LaunchTarget =>
    !!app && typeof app === 'object' && 'packageName' in app && 'label' in app &&
    typeof app.packageName === 'string' && !!app.packageName && typeof app.label === 'string' && !!app.label) : []
}

export function exactApp(apps: LaunchTarget[], name: string): LaunchTarget | undefined {
  const fold = (s: string) => s.trim().normalize('NFKC').toLowerCase().replace(/\s+/gu, ' ')
  const query = fold(name)
  const matches = apps.filter(app => fold(app.label) === query)
  return matches.length === 1 ? matches[0] : undefined
}
