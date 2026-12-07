import { beforeEach, describe, expect, it } from 'vitest'
import type { KeepAliveState, OverlayBallState } from '../platform/types'
import {
  FGS_HINT_MIN_INTERVAL_MS,
  FGS_HINT_STORAGE_KEY,
  dismissFgsHint,
  isForegroundDenial,
  keepAliveDenied,
  markFgsHintShown,
  overlayDenied,
  readFgsHintRecord,
  shouldShowFgsHint,
} from './fgsHint'

const keepAlive = (patch: Partial<KeepAliveState>): KeepAliveState => ({
  keepRuntimeInBackground: true,
  foregroundServiceActive: false,
  notificationPermission: 'granted',
  deviceShellReady: false,
  reconnectRequired: false,
  lastIntent: 'unknown',
  lastTurnCompletedAtMillis: 0,
  turnCompletionSequence: 0,
  ...patch,
} as KeepAliveState)

const overlay = (patch: Partial<OverlayBallState>): OverlayBallState => ({
  enabled: true,
  canDrawOverlays: true,
  serviceActive: false,
  ...patch,
})

describe('前台服务被拒的轻提示规则', () => {
  beforeEach(() => window.localStorage.clear())

  it('只有原生侧留下「系统拒绝」令牌才算被拒', () => {
    expect(isForegroundDenial('foreground_declined')).toBe(true)
    expect(isForegroundDenial('start_disallowed')).toBe(true)
    expect(isForegroundDenial(null)).toBe(false)
    expect(isForegroundDenial(undefined)).toBe(false)
    expect(isForegroundDenial('overlay_denied')).toBe(false)
  })

  it('服务没运行但没有拒绝令牌（Harness 没在跑）不算被拦截', () => {
    expect(keepAliveDenied(keepAlive({}))).toBe(false)
    expect(keepAliveDenied(keepAlive({ notificationPermission: 'prompt' }))).toBe(false)
    expect(keepAliveDenied(keepAlive({ foregroundStartError: null }))).toBe(false)
  })

  it('有拒绝令牌且服务确实没起来才算；服务已运行或开关已关都不算', () => {
    expect(keepAliveDenied(keepAlive({ foregroundStartError: 'start_disallowed' }))).toBe(true)
    expect(keepAliveDenied(keepAlive({ foregroundStartError: 'foreground_declined' }))).toBe(true)
    expect(keepAliveDenied(keepAlive({ foregroundStartError: 'start_disallowed', foregroundServiceActive: true }))).toBe(false)
    expect(keepAliveDenied(keepAlive({ foregroundStartError: 'start_disallowed', keepRuntimeInBackground: false }))).toBe(false)
  })

  it('悬浮球：未知或缺省令牌不再默认当作厂商拦截', () => {
    expect(overlayDenied(overlay({}))).toBe(false)
    expect(overlayDenied(overlay({ startError: null }))).toBe(false)
    expect(overlayDenied(overlay({ startError: 'inflate_failed' }))).toBe(false)
    expect(overlayDenied(overlay({ startError: 'start_disallowed' }))).toBe(true)
    expect(overlayDenied(overlay({ startError: 'start_disallowed', canDrawOverlays: false }))).toBe(false)
    expect(overlayDenied(overlay({ startError: 'start_disallowed', serviceActive: true }))).toBe(false)
  })

  it('第一次可以提示；提示过后一周内不再提示，过了才可以再来', () => {
    const t0 = 1_800_000_000_000
    expect(shouldShowFgsHint(readFgsHintRecord(), t0)).toBe(true)
    markFgsHintShown(t0)
    expect(shouldShowFgsHint(readFgsHintRecord(), t0 + 1000)).toBe(false)
    expect(shouldShowFgsHint(readFgsHintRecord(), t0 + FGS_HINT_MIN_INTERVAL_MS - 1)).toBe(false)
    expect(shouldShowFgsHint(readFgsHintRecord(), t0 + FGS_HINT_MIN_INTERVAL_MS)).toBe(true)
  })

  it('点了「不再提醒」之后永远不会再提示', () => {
    markFgsHintShown(1)
    dismissFgsHint()
    expect(readFgsHintRecord().dismissed).toBe(true)
    expect(shouldShowFgsHint(readFgsHintRecord(), Number.MAX_SAFE_INTEGER)).toBe(false)
  })

  it('本地记录损坏时按「没提示过」处理，不抛错', () => {
    window.localStorage.setItem(FGS_HINT_STORAGE_KEY, '{oops')
    expect(readFgsHintRecord()).toEqual({ dismissed: false, shownAt: 0 })
    window.localStorage.setItem(FGS_HINT_STORAGE_KEY, '"x"')
    expect(readFgsHintRecord()).toEqual({ dismissed: false, shownAt: 0 })
  })
})
