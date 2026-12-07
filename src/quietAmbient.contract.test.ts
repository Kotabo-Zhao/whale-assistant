import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

describe('quiet ambient contracts', () => {
  const read = (path: string) => readFileSync(resolve(process.cwd(), path), 'utf8')
  const manifest = read('android/app/src/main/AndroidManifest.xml')
  const gradle = read('android/app/build.gradle')
  const onboarding = read('src/components/Onboarding.tsx')

  it('keeps the application id and the existing foreground service types', () => {
    expect(gradle).toContain("applicationId 'io.deepseekharness.mobile'")
    expect(manifest).toContain('android:foregroundServiceType="specialUse"')
    expect(manifest).toContain('android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE')
    expect(manifest).toContain('android:foregroundServiceType="mediaProjection"')
    expect(manifest).toContain('InterruptionDismissReceiver')
    expect(manifest).not.toContain('android.permission.SCHEDULE_EXACT_ALARM')
  })

  it('keeps the smoke markers on the welcome card', () => {
    expect(onboarding).toContain('onboarding-dialog')
    expect(onboarding).toContain("t('欢迎使用鲸鱼助手')")
    expect(onboarding).toContain("t('跳过引导')")
    expect(onboarding).toContain("t('先使用本地资料')")
    expect(onboarding).toContain("t('配置 AI 对话')")
    expect(onboarding).not.toContain('aria-modal')
    expect(onboarding).not.toContain('安装运行时')
  })
})