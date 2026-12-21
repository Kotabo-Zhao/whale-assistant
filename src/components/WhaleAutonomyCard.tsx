import { useEffect, useState } from 'react'
import { Bell, Accessibility, Sparkles, Mic } from 'lucide-react'
import { t } from '../i18n'
import { runtimeBridge } from '../platform/native'
import type { CompanionQuickSettings, WhaleVoiceConfig } from '../platform/types'
import { AUTONOMY_PRESETS, type AutonomyPresetId } from '../ui/whaleUiPreferences'

const STORAGE_KEY = 'whale.autonomyPreset.v1'
const shortcutNames: Record<AutonomyPresetId, string> = {
  fluent: '全部开启', balanced: '工具与记忆', strict: '全部关闭',
}

type MasterSwitchKey = 'masterPetFullAccess' | 'masterMemoryAndRag' | 'masterProactiveAndNotify'

const MASTER_SWITCHES: Array<{ key: MasterSwitchKey; title: string; hint: string }> = [
  {
    key: 'masterPetFullAccess',
    title: '桌宠使用工具',
    hint: '允许桌宠读取和修改记忆、调用工具并安排后台任务。',
  },
  {
    key: 'masterMemoryAndRag',
    title: '记住我的偏好',
    hint: '允许小鲸读写资料、提取偏好并在后台整理记忆。',
  },
  {
    key: 'masterProactiveAndNotify',
    title: '主动提醒',
    hint: '允许读取日历和通知，整理简报并主动提醒我。',
  },
]


const PRESET_MASTER_FLAGS: Record<AutonomyPresetId, Record<MasterSwitchKey, boolean>> = {
  fluent: {
    masterPetFullAccess: true,
    masterMemoryAndRag: true,
    masterProactiveAndNotify: true,
  },
  balanced: {
    masterPetFullAccess: true,
    masterMemoryAndRag: true,
    masterProactiveAndNotify: false,
  },
  strict: {
    masterPetFullAccess: false,
    masterMemoryAndRag: false,
    masterProactiveAndNotify: false,
  },
}

function readMasterState(snapshot: CompanionQuickSettings): Record<MasterSwitchKey, boolean> {
  return {
    masterPetFullAccess:
      snapshot.masterPetFullAccess ?? (snapshot.bubbleMemoryAccess && snapshot.knowledgeModelAccess),
    masterMemoryAndRag:
      snapshot.masterMemoryAndRag ??
      (snapshot.memoryEnabled && snapshot.knowledgeModelAccess && snapshot.knowledgeModelWrite),
    masterProactiveAndNotify:
      snapshot.masterProactiveAndNotify ??
      (snapshot.notificationCapture && snapshot.notificationBubbles && snapshot.reminders),
  }
}

function matchingPreset(flags: Record<MasterSwitchKey, boolean>) {
  return AUTONOMY_PRESETS.find(preset =>
    MASTER_SWITCHES.every(({ key }) => PRESET_MASTER_FLAGS[preset.id][key] === flags[key]))
}

export interface WhaleAutonomyCardProps {
  onOpenOverlay?: () => void
  onOpenAccessibility?: () => void
  onOpenNotifications?: () => void
}

export function WhaleAutonomyCard({
  onOpenOverlay,
  onOpenAccessibility,
  onOpenNotifications,
}: WhaleAutonomyCardProps) {
  const [masters, setMasters] = useState<Record<MasterSwitchKey, boolean> | null>(null)
  const [attempt, retry] = useState(0)
  const [syncState, setSyncState] = useState<'idle' | 'saving' | 'saved' | 'error'>('idle')
  const [voiceCfg, setVoiceCfg] = useState<WhaleVoiceConfig>({
    configured: false,
    baseUrl: 'https://api.siliconflow.cn/v1',
    voice: 'diana',
    speed: 1.05,
    autoSpeakPet: true,
    hasRecordPermission: false,
  })
  const [voiceKeyInput, setVoiceKeyInput] = useState('')
  const [voiceStatus, setVoiceStatus] = useState('')
  const [petSizeDp, setPetSizeDp] = useState(88)
  const [nativeNotifOn, setNativeNotifOn] = useState(true)
  const [floatingIslandOn, setFloatingIslandOn] = useState(false)
  const [voiceOpen, setVoiceOpen] = useState(false)
  const [reviewVoice, setReviewVoice] = useState(() => window.localStorage.getItem('whale.voice.review') === '1')

  useEffect(() => {
    let active = true
    void Promise.resolve()
      .then(() => runtimeBridge.getCompanionQuickSettings())
      .then(snapshot => {
        if (active) setMasters(readMasterState(snapshot))
      })
      .catch(() => { if (active) setSyncState('error') })
    return () => { active = false }
  }, [attempt])

  useEffect(() => {
    let active = true
    if (runtimeBridge.companionDashboard) {
      void runtimeBridge.companionDashboard({ operation: 'liveIslandPrefs' })
        .then(res => {
          if (!active || !res || typeof res !== 'object') return
          const prefs = res as { nativeNotif?: boolean; floatingIsland?: boolean }
          if (typeof prefs.nativeNotif === 'boolean') setNativeNotifOn(prefs.nativeNotif)
          if (typeof prefs.floatingIsland === 'boolean') setFloatingIslandOn(prefs.floatingIsland)
        })
        .catch(() => undefined)
    }
    const onIslandSync = (ev: Event) => {
      const detail = (ev as CustomEvent<{ nativeNotif?: boolean; floatingIsland?: boolean }>).detail
      if (!detail) return
      if (typeof detail.nativeNotif === 'boolean') setNativeNotifOn(detail.nativeNotif)
      if (typeof detail.floatingIsland === 'boolean') setFloatingIslandOn(detail.floatingIsland)
    }
    window.addEventListener('whale:live-island-prefs', onIslandSync)
    return () => {
      active = false
      window.removeEventListener('whale:live-island-prefs', onIslandSync)
    }
  }, [])

  useEffect(() => {
    if (!voiceOpen) return
    let active = true
    if (runtimeBridge.getVoiceConfig) {
      void runtimeBridge.getVoiceConfig()
        .then(cfg => { if (active && cfg) setVoiceCfg(cfg) })
        .catch(() => undefined)
    }
    if (runtimeBridge.getPetSize) {
      void runtimeBridge.getPetSize()
        .then(res => { if (active && res && typeof res.sizeDp === 'number') setPetSizeDp(res.sizeDp) })
        .catch(() => undefined)
    }
    return () => { active = false }
  }, [voiceOpen])

  // A preset is just a shortcut. Native settings may have changed independently
  // or may overlap, so a saved preset name cannot stand in for actual permissions.
  const activeAutonomy = masters && matchingPreset(masters)

  const applySettings = async (keys: MasterSwitchKey[], desired: Record<MasterSwitchKey, boolean>) => {
    if (!masters || syncState === 'saving') return
    setSyncState('saving')
    try {
      let latest = masters
      for (const key of keys) {
        latest = readMasterState(await runtimeBridge.setCompanionQuickSetting(key, desired[key]))
      }
      setMasters(latest)
      const matches = keys.every(key => latest[key] === desired[key])
      setSyncState(matches ? 'saved' : 'error')
      if (!matches) return
      const preset = matchingPreset(latest)
      try {
        if (preset) window.localStorage.setItem(STORAGE_KEY, preset.id)
        else window.localStorage.removeItem(STORAGE_KEY)
      } catch { /* The native settings have already been applied. */ }
    } catch {
      try {
        setMasters(readMasterState(await runtimeBridge.getCompanionQuickSettings()))
      } catch {
        setMasters(null)
      }
      setSyncState('error')
    }
  }

  const saveVoice = async (patch: { apiKey?: string; voice?: string; autoSpeakPet?: boolean }): Promise<void> => {
    if (!runtimeBridge.saveVoiceConfig) return
    try {
      const next = await runtimeBridge.saveVoiceConfig(patch)
      setVoiceCfg(next)
      if (patch.apiKey !== undefined) setVoiceKeyInput('')
      setVoiceStatus(t('语音配置已保存'))
    } catch {
      setVoiceStatus('')
    }
  }

  return (
    <section className="whale-autonomy-card" aria-label={t('执行与权限模式')}>
      <div className="whale-autonomy-head">
        <strong>{t('小鲸能做什么')}</strong>
        {syncState === 'saving' && <span role="status">{t('同步中…')}</span>}
        {syncState === 'saved' && <span role="status">{t('已生效')}</span>}
      </div>
      {!masters && (syncState === 'error'
        ? <button type="button" onClick={() => { setSyncState('idle'); retry(n => n + 1) }}>{t('权限读取失败，点此重试')}</button>
        : <p role="status">{t('正在读取权限…')}</p>)}
      {masters && <>
        {syncState === 'error' && <p role="alert">{t('上次更改未能确认，请检查开关状态。')}</p>}
        <div className="whale-autonomy-pills" role="radiogroup" aria-label={t('自治模式')}>
          {AUTONOMY_PRESETS.map(preset => (
            <button
              key={preset.id}
              type="button"
              role="radio"
              aria-checked={activeAutonomy?.id === preset.id}
              disabled={syncState === 'saving'}
              className={'whale-autonomy-pill' + (activeAutonomy?.id === preset.id ? ' is-active' : '')}
              onClick={() => { void applySettings(MASTER_SWITCHES.map(item => item.key), PRESET_MASTER_FLAGS[preset.id]) }}
            >
              {t(shortcutNames[preset.id])}
            </button>
          ))}
        </div>
        <p className="whale-autonomy-desc">{activeAutonomy ? t('更改模式会同步调整下方三个开关。') : t('已单独设置，以下方开关为准。')}</p>
        <div className="whale-master-switches" aria-label={t('核心权限总开关')}>
          {MASTER_SWITCHES.map(item => (
            <label key={item.key} className="whale-master-row">
              <span className="whale-master-copy">
                <strong>{t(item.title)}</strong>
                <small>{t(item.hint)}</small>
              </span>
              <input
                type="checkbox"
                role="switch"
                checked={masters[item.key]}
                disabled={syncState === 'saving'}
                onChange={event => { void applySettings([item.key], { ...masters, [item.key]: event.target.checked }) }}
              />
            </label>
          ))}
        </div>
      </>}
      <details className="whale-voice-box whale-collapsible">
        <summary>{t('任务进度显示')}</summary>
        <div className="whale-island-quickbar" aria-label={t('灵动岛与实况通知')}>
          <div className="whale-island-quickbar-label">
            <strong>{t('灵动岛与实况进度')}</strong>
            <small>{t('任务运行时自动弹出，可分别开关')}</small>
          </div>
          <div className="whale-island-quickbar-chips">
            <button
              type="button"
              className={'whale-island-chip' + (nativeNotifOn ? ' is-on' : '')}
              aria-pressed={nativeNotifOn}
              onClick={() => {
                const next = !nativeNotifOn
                setNativeNotifOn(next)
                window.dispatchEvent(new CustomEvent('whale:live-island-prefs', { detail: { nativeNotif: next } }))
                void runtimeBridge.companionDashboard?.({ operation: 'liveIslandPrefs', nativeNotif: next }).catch(() => undefined)
              }}
            >
              {nativeNotifOn ? '● ' : '○ '}{t('系统实况通知')}
            </button>
            <button
              type="button"
              className={'whale-island-chip' + (floatingIslandOn ? ' is-on' : '')}
              aria-pressed={floatingIslandOn}
              onClick={() => {
                const next = !floatingIslandOn
                setFloatingIslandOn(next)
                window.dispatchEvent(new CustomEvent('whale:live-island-prefs', { detail: { floatingIsland: next } }))
                void runtimeBridge.companionDashboard?.({ operation: 'liveIslandPrefs', floatingIsland: next }).catch(() => undefined)
              }}
            >
              {floatingIslandOn ? '● ' : '○ '}{t('自绘顶部岛')}
            </button>
          </div>
        </div>
      </details>

      <details className="whale-voice-box whale-collapsible" onToggle={event => setVoiceOpen(event.currentTarget.open)}>
        <summary>{t('语音和桌宠大小')}</summary>
        <div className="tide-voice-options">
          {voiceStatus && <span role="status">{voiceStatus}</span>}
          <label className="review-voice">
            <input type="checkbox" checked={reviewVoice} onChange={event => {
              try {
                localStorage.setItem('whale.voice.review', event.target.checked ? '1' : '0')
                setReviewVoice(event.target.checked)
              } catch {
                setVoiceStatus(t('未能保存，请重试'))
              }
            }}/>
            {t('语音转写后先编辑')}
          </label>
          <div className="whale-size-slider-row">
            <small>44</small>
            <input
              type="range"
              min={44}
              max={160}
              step={1}
              value={petSizeDp}
              aria-label={t('桌宠大小无级调节')}
              onChange={e => {
                const next = Number(e.target.value)
                setPetSizeDp(next)
                void runtimeBridge.setPetSize?.(next).catch(() => undefined)
              }}
            />
            <small>160</small>
          </div>
          <div className="whale-voice-row">
            <input
              type="password"
              value={voiceKeyInput}
              placeholder={t('硅基流动 API Key（免费听 + 拟人说）')}
              onChange={e => setVoiceKeyInput(e.target.value)}
            />
            <button
              type="button"
              className="whale-perm-chip"
              disabled={!voiceKeyInput.trim()}
              onClick={() => { void saveVoice({ apiKey: voiceKeyInput.trim() }) }}
            >
              {t('保存语音 Key')}
            </button>
          </div>
          <div className="whale-voice-row">
            <button
              type="button"
              className="whale-perm-chip"
              onClick={() => {
                void runtimeBridge.requestRecordAudioPermission?.().then(res => {
                  if (res?.granted) setVoiceCfg(prev => ({ ...prev, hasRecordPermission: true }))
                })
              }}
            >
              <Mic size={13} aria-hidden="true" />
              {voiceCfg.hasRecordPermission ? t('麦克风已授权') : t('授予麦克风权限')}
            </button>
          </div>
        </div>
      </details>

      {(onOpenOverlay || onOpenAccessibility || onOpenNotifications) && (
        <div className="whale-perm-shortcuts" aria-label={t('系统权限快捷授权')}>
          {onOpenOverlay && (
            <button type="button" className="whale-perm-chip" onClick={onOpenOverlay}>
              <Sparkles size={13} aria-hidden="true" />
              {t('悬浮桌宠权限')}
            </button>
          )}
          {onOpenAccessibility && (
            <button type="button" className="whale-perm-chip" onClick={onOpenAccessibility}>
              <Accessibility size={13} aria-hidden="true" />
              {t('无障碍屏控')}
            </button>
          )}
          {onOpenNotifications && (
            <button type="button" className="whale-perm-chip" onClick={onOpenNotifications}>
              <Bell size={13} aria-hidden="true" />
              {t('系统权限与备份')}
            </button>
          )}
        </div>
      )}
    </section>
  )
}
