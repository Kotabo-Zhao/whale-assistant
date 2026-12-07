/**
 * 「前台服务被系统拦截」的轻提示规则：纯函数 + 一条本地记录，不弹窗。
 *
 * 为什么不再弹模态：服务没起来有三种情况——① 用户没开 Harness，策略本来就不拉起服务；
 * ② 系统真的拒绝了前台服务（原生侧留下 foreground_declined / start_disallowed 令牌）；
 * ③ 还在启动。只有 ② 值得说，且说一次就够：后台拉起被拒是 Android 12+ 的常态，
 * 任务已经记下并会在下次打开时继续，不需要用户立刻动手。
 */
import type { KeepAliveState, OverlayBallState } from '../platform/types'

export type FgsHintFeature = 'keepAlive' | 'overlayBall'

export const FGS_HINT_STORAGE_KEY = 'whale.fgsHint.v1'
/** 没点「不再提醒」时，同一台设备两次提示之间至少隔这么久。 */
export const FGS_HINT_MIN_INTERVAL_MS = 7 * 24 * 60 * 60 * 1000

export interface FgsHintRecord {
  dismissed: boolean
  shownAt: number
}

const DENIAL_TOKENS: ReadonlySet<string> = new Set(['foreground_declined', 'start_disallowed'])

export function isForegroundDenial(token: string | null | undefined): boolean {
  return typeof token === 'string' && DENIAL_TOKENS.has(token)
}

/** 后台保持：只有原生侧确认「系统拒绝了」才算；服务没运行本身不是证据。 */
export function keepAliveDenied(state: KeepAliveState): boolean {
  return state.keepRuntimeInBackground === true
    && !state.foregroundServiceActive
    && isForegroundDenial(state.foregroundStartError)
}

/** 悬浮球：已有悬浮窗权限、开关开着、服务没起来，且失败令牌是系统拒绝。 */
export function overlayDenied(state: OverlayBallState): boolean {
  return state.enabled === true
    && state.canDrawOverlays
    && !state.serviceActive
    && isForegroundDenial(state.startError)
}

export function shouldShowFgsHint(record: FgsHintRecord, now: number): boolean {
  if (record.dismissed) return false
  return record.shownAt <= 0 || now - record.shownAt >= FGS_HINT_MIN_INTERVAL_MS
}

export function readFgsHintRecord(): FgsHintRecord {
  try {
    const raw = window.localStorage.getItem(FGS_HINT_STORAGE_KEY)
    if (raw === null) return { dismissed: false, shownAt: 0 }
    const parsed: unknown = JSON.parse(raw)
    if (typeof parsed !== 'object' || parsed === null) return { dismissed: false, shownAt: 0 }
    const { dismissed, shownAt } = parsed as Record<string, unknown>
    return {
      dismissed: dismissed === true,
      shownAt: typeof shownAt === 'number' && Number.isFinite(shownAt) ? shownAt : 0,
    }
  } catch {
    return { dismissed: false, shownAt: 0 }
  }
}

function writeFgsHintRecord(record: FgsHintRecord): void {
  try { window.localStorage.setItem(FGS_HINT_STORAGE_KEY, JSON.stringify(record)) } catch { /* 受限 WebView：只在内存里生效 */ }
}

export function markFgsHintShown(now: number): void {
  writeFgsHintRecord({ ...readFgsHintRecord(), shownAt: now })
}

export function dismissFgsHint(): void {
  writeFgsHintRecord({ ...readFgsHintRecord(), dismissed: true })
}
