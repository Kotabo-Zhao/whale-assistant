import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

// vitest 的 cwd 是仓库根。jsdom 下 import.meta.url 是 http 地址，不能拿来读文件。
const read = (path: string) => readFileSync(resolve(process.cwd(), path), 'utf8')
const script = read('scripts/ci-emulator-smoke.sh')
const hook = read('android/app/src/main/java/io/deepseekharness/mobile/SmokeOnboarding.kt')
const activity = read('android/app/src/main/java/io/deepseekharness/mobile/MainActivity.kt')

describe('模拟器冒烟先关掉引导再截聊天页和我的页', () => {
  it('调试包才会收下跳过引导的启动参数，并且页面标记和引导存储键一致', () => {
    expect(hook).toContain('io.deepseekharness.mobile.extra.SKIP_ONBOARDING')
    expect(script).toContain('io.deepseekharness.mobile.extra.SKIP_ONBOARDING')
    expect(hook).toContain("dsh-mobile-onboarding-v1")
    expect(hook).toContain('.onboarding-dialog')
    expect(hook).toContain('.account-workspace')
    expect(hook.indexOf('.account-workspace')).toBeLessThan(hook.indexOf('.whale-chat-screen'))
    expect(hook).toContain('debuggable && skipRequested')
    expect(activity).toContain('SmokeOnboarding.shouldApply')
    expect(activity).toContain('FLAG_DEBUGGABLE')
  })

  it('脚本要等到聊天页和我的页的标记，引导还在或两张图一样就失败', () => {
    expect(script).toContain('whale-page:chat')
    expect(script).toContain('whale-page:account')
    expect(script).toContain('io.deepseekharness.mobile.extra.SMOKE_PAGE')
    expect(hook).toContain('io.deepseekharness.mobile.extra.SMOKE_PAGE')
    expect(hook).toContain('button.bottom-navigation-item')
    expect(hook).toContain("detail:'settings'")
    expect(script).toContain('WebView')
    expect(script).toContain('Welcome to Whale Assistant')
    expect(script).toContain('欢迎使用鲸鱼助手')
    expect(script).toContain('Skip setup')
    // 「我的」页本身有「设置桌宠」这一节，不能把它当成引导还在。
    const phrases = script.match(/ONBOARDING_PHRASES="([^"]+)"/)?.[1] ?? ''
    expect(phrases).not.toContain('设置桌宠')
    expect(phrases).not.toContain('Set up the desktop pet')
    expect(script).toContain('visual_ok')
    expect(script).toContain('cmp -s')
    expect(script).not.toMatch(/cp\s+["']?\$OUT_DIR\/visual-cute-chat\.png["']?\s+["']?\$OUT_DIR\/smoke-after-tap\.png/)
    expect(script.indexOf('whale-page:chat')).toBeLessThan(script.indexOf('whale-page:account'))
  })

  it('进程、FATAL 和 ANR 检查仍在，页面失败不会跳过它们', () => {
    expect(script).toContain('App PID after 14s')
    expect(script).toContain('PID_AFTER')
    expect(script).toContain('FATAL EXCEPTION')
    expect(script).toContain('ANR in')
    const failure = script.slice(script.lastIndexOf('RESULT: FAILED'))
    expect(script.slice(0, script.indexOf('RESULT: FAILED'))).toContain('FATAL_COUNT')
    expect(failure).toContain('exit 1')
    expect(script).toMatch(/\[ -z "\$PID" \] \|\| \[ -z "\$PID_AFTER" \] \|\| \[ "\$FATAL_COUNT" -gt 0 \] \|\| \[ "\$visual_ok" -ne 1 \]/)
  })
})
