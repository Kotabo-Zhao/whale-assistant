import { useRef, useState } from 'react'
import { t, useLanguage, saveLanguage } from '../i18n'
import { ArrowRight, BookOpen, KeyRound, MessageCircle, Sparkles, X } from 'lucide-react'
import type { RuntimeSettings, RuntimeSettingsUpdate, RuntimeState } from '../platform/types'

export const ONBOARDING_STORAGE_KEY = 'dsh-mobile-onboarding-v1'

interface OnboardingProps {
  busy: string | null
  runtime: RuntimeState
  settings: RuntimeSettings | null
  onInstall: () => void
  /**
   * 在线安装入口。首次欢迎不再挡住去装运行环境；这个回调留给调用方，安装改在设置里做。
   */
  onOpenVersions?: () => void
  onOpenLibrary?: () => void
  onOpenPet?: () => void
  onDone: () => void
  onSaveSettings?: (settings: RuntimeSettingsUpdate) => Promise<boolean>
}

function normalizeApiKey(raw: string): string {
  return raw
    .replace(/[\u200b-\u200d\ufeff]/gi, '')
    .replace(/\s+/g, '')
    .replace(/^bearer/i, '')
    .replace(/^["'`]+|["'`]+$/g, '')
}

/**
 * 首次进入不再用整屏模态挡住应用。卡片可以关掉，也可以先去看本地资料或桌宠。
 * 密钥可以后填；没有密钥时对话会说明原因，不把人卡在这一步。
 */
export function Onboarding({
  busy, settings, onOpenLibrary, onOpenPet, onDone, onSaveSettings,
}: OnboardingProps) {
  const language = useLanguage()
  const [saving, setSaving] = useState(false)
  const [saveFailed, setSaveFailed] = useState(false)
  const [keyLength, setKeyLength] = useState(0)
  const [keyCleaned, setKeyCleaned] = useState(false)
  const [unmask, setUnmask] = useState(false)
  const [showKey, setShowKey] = useState(false)
  const keyInput = useRef<HTMLInputElement | null>(null)
  const savePending = useRef(false)

  const keyConfiguredHere = settings?.configuredModelProviders.includes('deepseek') === true
  const baseSettings = settings ?? {
    manifestUrl: '',
    manifestSha256: '',
    keepScreenAwake: true,
    terminalFontSize: 14,
    configuredModelProviders: [],
  }

  const syncApiKey = (input: HTMLInputElement): void => {
    const normalized = normalizeApiKey(input.value)
    setKeyLength(normalized.length)
    setKeyCleaned(normalized !== input.value)
  }

  const saveModelSettings = async (): Promise<void> => {
    if (busy !== null || savePending.current || settings === null || onSaveSettings === undefined) return
    const apiKey = normalizeApiKey(keyInput.current?.value ?? '')
    if (apiKey === '') return
    savePending.current = true
    setSaving(true)
    setSaveFailed(false)
    try {
      const saved = await onSaveSettings({ ...baseSettings, providerApiKeys: { deepseek: apiKey } })
      if (saved) {
        if (keyInput.current !== null) keyInput.current.value = ''
        setKeyLength(0)
        setKeyCleaned(false)
        onDone()
      } else setSaveFailed(true)
    } catch {
      setSaveFailed(true)
    } finally {
      savePending.current = false
      setSaving(false)
    }
  }

  return (
    <div className="onboarding-banner">
      <section className="dialog onboarding-dialog" aria-labelledby="onboarding-title">
        <button className="dialog-close" type="button" aria-label={t('跳过引导')} onClick={onDone}><X size={19} /></button>
        <h2 className="onboarding-title" id="onboarding-title">{t('欢迎使用鲸鱼助手')}</h2>
        <p>{t('可以先看本地资料和桌宠。密钥以后再填也行，对话需要时会说明。')}</p>
        {language === 'en' && (
          <button className="button button-secondary" type="button" onClick={() => { saveLanguage('zh-CN') }}>
            {t('切换到中文')}
          </button>
        )}
        <div className="onboarding-body onboarding-paths">
          {onOpenLibrary && (
            <button type="button" aria-label={t('先使用本地资料')} onClick={() => { onDone(); onOpenLibrary() }}>
              <BookOpen size={22} aria-hidden="true" /><span><strong>{t('先使用本地资料')}</strong></span><ArrowRight size={16} aria-hidden="true" />
            </button>
          )}
          {onOpenPet && (
            <button type="button" aria-label={t('设置桌宠')} onClick={() => { onDone(); onOpenPet() }}>
              <Sparkles size={22} aria-hidden="true" /><span><strong>{t('设置桌宠')}</strong></span><ArrowRight size={16} aria-hidden="true" />
            </button>
          )}
          <button type="button" aria-label={t('配置 AI 对话')} onClick={() => setShowKey(true)}>
            <MessageCircle size={22} aria-hidden="true" /><span><strong>{t('配置 AI 对话')}</strong><small>{t('需要对话时再填密钥')}</small></span><ArrowRight size={16} aria-hidden="true" />
          </button>
        </div>
        {showKey && (
          <form className="onboarding-body" onSubmit={event => { event.preventDefault(); void saveModelSettings() }}>
            <p>{t('填好就能对话。密钥只留在这台手机上。')}</p>
            <label className="field">
              <span>DeepSeek API Key</span>
              <input
                ref={keyInput}
                type={unmask ? 'text' : 'password'}
                inputMode="text"
                autoComplete="off"
                autoCapitalize="none"
                autoCorrect="off"
                spellCheck={false}
                enterKeyHint="done"
                maxLength={512}
                placeholder={t('粘贴 API Key')}
                onChange={event => syncApiKey(event.currentTarget)}
                onInput={event => syncApiKey(event.currentTarget)}
                onPaste={() => {
                  window.setTimeout(() => {
                    if (keyInput.current !== null) syncApiKey(keyInput.current)
                  }, 0)
                }}
                onCompositionEnd={event => syncApiKey(event.currentTarget)}
                onBlur={event => syncApiKey(event.currentTarget)}
              />
            </label>
            <button type="button" className="button button-secondary" onClick={() => setUnmask(!unmask)}>{unmask ? t('隐藏密钥') : t('显示密钥')}</button>
            {keyCleaned && <p className="onboarding-status">{t('已自动去掉空格、换行与引号。')}</p>}
            <button className="button button-primary" type="submit" disabled={busy !== null || saving || settings === null || onSaveSettings === undefined || keyLength === 0}>
              <KeyRound size={18} />{t('保存 API Key')}
            </button>
            {keyConfiguredHere && <p className="onboarding-status">{t('已配置')}</p>}
            {saveFailed && <p role="status">{t('未能保存配置，输入已保留，请重试。')}</p>}
          </form>
        )}
        <div className="dialog-actions onboarding-nav">
          <button className="button button-primary" type="button" onClick={onDone}>{t('先开始用')}</button>
        </div>
      </section>
    </div>
  )
}
