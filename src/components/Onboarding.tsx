import { Capacitor } from '@capacitor/core'
import { Sheet } from '../personal/Sheet'
import { useRef, useState } from 'react'
import { t, useLanguage, saveLanguage } from '../i18n'
import { ArrowRight, BookOpen, KeyRound, MessageCircle, Sparkles, X } from 'lucide-react'
import type { RuntimeSettings, RuntimeSettingsUpdate, RuntimeState } from '../platform/types'

export const ONBOARDING_STORAGE_KEY = 'dsh-mobile-onboarding-v1'

interface OnboardingProps {
  connectOnly?: boolean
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
  connectOnly = false, busy, settings, onOpenLibrary, onOpenPet, onDone, onSaveSettings,
}: OnboardingProps) {
  const language = useLanguage()
  const [saving, setSaving] = useState(false)
  const [saveFailed, setSaveFailed] = useState(false)
  const [keyLength, setKeyLength] = useState(0)
  const [keyCleaned, setKeyCleaned] = useState(false)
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

  const keyField = (
    <input
      ref={keyInput}
      data-focus=""
      disabled={saving}
      type="password"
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
  )
  const canSave = busy === null && !saving && settings !== null && onSaveSettings !== undefined && keyLength > 0
  if (connectOnly) {
    const en = language === 'en'
    return <Sheet title={en ? 'Connect DeepSeek' : '开启智能对话'} onClose={onDone} busy={saving}>
      <form className="tide-form" onSubmit={event => { event.preventDefault(); void saveModelSettings() }}>
        <p>{en ? 'DeepSeek processes your messages and charges by usage. Notes and reminders work offline.' : '对话由 DeepSeek 处理，按用量计费。随手记和提醒可以离线使用。'}</p>
        {Capacitor.isNativePlatform() ? <>
          <label><span>DeepSeek API Key</span>{keyField}</label>
          {saveFailed && <p role="alert">{t('未能保存配置，输入已保留，请重试。')}</p>}
          <button type="submit" className="tide-cta" disabled={!canSave}>{saving ? (en ? 'Saving…' : '正在保存…') : (en ? 'Save and continue' : '保存并继续')}</button>
        </> : <p>{en ? 'Connect from the Android app. This preview does not save API keys.' : '请在安卓客户端连接。网页预览不保存密钥。'}</p>}
      </form>
    </Sheet>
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
            <p>{language === 'en' ? 'Use your own DeepSeek service. Messages you send go to DeepSeek and may incur charges.' : '连接你自己的 DeepSeek 服务。发送的对话会交给 DeepSeek 处理，按实际用量计费。'}</p>
            <label className="field">
              <span>DeepSeek API Key</span>
              {keyField}
            </label>
            {keyCleaned && <p className="onboarding-status">{t('已自动去掉空格、换行与引号。')}</p>}
            <button className="button button-primary" type="submit" disabled={!canSave}>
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
