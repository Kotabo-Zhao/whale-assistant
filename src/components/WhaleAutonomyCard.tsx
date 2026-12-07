import { useEffect, useState } from 'react'
import { Bell, Accessibility, Sparkles, Mic } from 'lucide-react'
import { t } from '../i18n'
import { WhalePowerHub } from './WhalePowerHub'
import { runtimeBridge } from '../platform/native'
import type { CompanionQuickSettings, WhaleVoiceConfig } from '../platform/types'
import {
  AUTONOMY_PRESETS,
  DEFAULT_AUTONOMY_PRESET,
  resolveAutonomyPreset,
  type AutonomyPresetId,
} from '../ui/whaleUiPreferences'

const STORAGE_KEY = 'whale.autonomyPreset.v1'

type MasterSwitchKey = 'masterPetFullAccess' | 'masterMemoryAndRag' | 'masterProactiveAndNotify'

const MASTER_SWITCHES: Array<{ key: MasterSwitchKey; title: string; hint: string }> = [
  {
    key: 'masterPetFullAccess',
    title: '桌宠与后台 Worker 完全权限',
    hint: '赋予桌宠与 App 主界面同等完全权限，可直接读写记忆资料、调用工具并派发后台 Worker。',
  },
  {
    key: 'masterMemoryAndRag',
    title: '记忆、资料库与后台理解全自动',
    hint: '合并长期记忆、资料库读写、自动提取偏好与后台语义理解，一键全开。',
  },
  {
    key: 'masterProactiveAndNotify',
    title: '主动陪伴、通知与日程简报',
    hint: '合并通知摘要、桌面气泡、日历读取、休息提醒与每日简报。',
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

function readMasterState(snapshot: CompanionQuickSettings | null): Record<MasterSwitchKey, boolean> {
  if (!snapshot) {
    return {
      masterPetFullAccess: true,
      masterMemoryAndRag: true,
      masterProactiveAndNotify: false,
    }
  }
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
  const [autonomyId, setAutonomyId] = useState<AutonomyPresetId>(() => {
    try {
      return resolveAutonomyPreset(window.localStorage.getItem(STORAGE_KEY)).id
    } catch {
      return DEFAULT_AUTONOMY_PRESET
    }
  })
  const [masters, setMasters] = useState<Record<MasterSwitchKey, boolean>>(() =>
    PRESET_MASTER_FLAGS[resolveAutonomyPreset(autonomyId).id],
  )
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
  const [telemetry, setTelemetry] = useState<{ total: number; cachePct: number; backgroundCachePct: number; compressPct: number } | null>(null)

  useEffect(() => {
    let active = true
    void Promise.resolve()
      .then(() => runtimeBridge.getCompanionQuickSettings())
      .then(snapshot => {
        if (active && snapshot) setMasters(readMasterState(snapshot))
      })
      .catch(() => {
        // Keep local preset defaults on web preview.
      })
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
    if (runtimeBridge.companionDashboard) {
      void runtimeBridge.companionDashboard({ operation: 'usageSummary' })
        .then(res => {
          if (!active || !res || typeof res !== 'object') return
          const u = res as { chatTokens?: number; petTokens?: number; workerTokens?: number; bgTokens?: number; phoneTokens?: number; cacheHitRatio?: number; chatCacheHitRatio?: number; backgroundCacheHitRatio?: number; compressionRatio?: number }
          const total = (u.chatTokens ?? 0) + (u.petTokens ?? 0) + (u.workerTokens ?? 0) + (u.bgTokens ?? 0) + (u.phoneTokens ?? 0)
          const cachePct = Math.round((u.chatCacheHitRatio ?? u.cacheHitRatio ?? 0) * 100)
          const backgroundCachePct = Math.round((u.backgroundCacheHitRatio ?? 0) * 100)
          const compressPct = Math.round((u.compressionRatio ?? 0) * 100)
          setTelemetry({ total, cachePct, backgroundCachePct, compressPct })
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

  const activeAutonomy = resolveAutonomyPreset(autonomyId)

  const selectAutonomy = async (id: AutonomyPresetId): Promise<void> => {
    setAutonomyId(id)
    const nextMasters = PRESET_MASTER_FLAGS[id]
    setMasters(nextMasters)
    setSyncState('saving')
    try {
      window.localStorage.setItem(STORAGE_KEY, id)
    } catch {
      // Ignore private-mode storage errors.
    }
    try {
      let latest: CompanionQuickSettings | null = null
      for (const key of Object.keys(nextMasters) as MasterSwitchKey[]) {
        latest = await runtimeBridge.setCompanionQuickSetting(key, nextMasters[key])
      }
      if (latest) setMasters(readMasterState(latest))
      setSyncState('saved')
    } catch {
      setSyncState('error')
    }
  }

  const toggleMaster = async (key: MasterSwitchKey, value: boolean): Promise<void> => {
    setMasters(prev => ({ ...prev, [key]: value }))
    setSyncState('saving')
    try {
      const latest = await runtimeBridge.setCompanionQuickSetting(key, value)
      if (latest) setMasters(readMasterState(latest))
      setSyncState('saved')
    } catch {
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
        <strong>{t('一站式权限与自治')}</strong>
        <span>
          {syncState === 'saving'
            ? t('同步中…')
            : syncState === 'saved'
              ? `${t(activeAutonomy.label)} · ${t('已生效')}`
              : t(activeAutonomy.label)}
        </span>
      </div>
      <div className="whale-autonomy-pills" role="radiogroup" aria-label={t('自治模式')}>
        {AUTONOMY_PRESETS.map(preset => (
          <button
            key={preset.id}
            type="button"
            role="radio"
            aria-checked={autonomyId === preset.id}
            disabled={syncState === 'saving'}
            className={'whale-autonomy-pill' + (autonomyId === preset.id ? ' is-active' : '')}
            onClick={() => { void selectAutonomy(preset.id) }}
          >
            {t(preset.label)}
          </button>
        ))}
      </div>
      <p className="whale-autonomy-desc">{t(activeAutonomy.description)}</p>
      {telemetry && (
        <div className="whale-telemetry-grid" aria-label={t('实时遥测仪表')}>
          <div className="whale-telemetry-cell">
            <strong>{telemetry.total >= 1000 ? `${(telemetry.total / 1000).toFixed(1)}k` : String(telemetry.total)}</strong>
            <small>{t('累计 Token')}</small>
          </div>
          <div className="whale-telemetry-cell">
            <strong>{telemetry.cachePct}%</strong>
            <small>{t('对话缓存命中率')}</small>
            <small>{t('后台缓存命中率')} {telemetry.backgroundCachePct}%</small>
          </div>
          <div className="whale-telemetry-cell">
            <strong>{telemetry.compressPct > 0 ? `${telemetry.compressPct}%` : '—'}</strong>
            <small>{t('上下文压缩')}</small>
          </div>
        </div>
      )}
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
              onChange={event => { void toggleMaster(item.key, event.target.checked) }}
            />
          </label>
        ))}
      </div>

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

      <details className="whale-voice-box whale-collapsible">
        <summary className="whale-voice-head" style={{ cursor: 'pointer', listStyle: 'none' }}>
          <strong>{t('桌宠尺寸与语音输入')}</strong>
          <span>{petSizeDp}dp · {voiceStatus || (voiceCfg.hasRecordPermission ? t('语音识别就绪') : t('需麦克风权限'))}</span>
        </summary>
        <div style={{ display: 'flex', flexDirection: 'column', gap: '10px', marginTop: '10px' }}>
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

      <details className="whale-voice-box whale-collapsible">
        <summary className="whale-voice-head" style={{ cursor: 'pointer', listStyle: 'none' }}>
          <strong>{t('扩展、MCP 与算力中心')}</strong>
          <span>{t('Token · Skills · 远程桥')}</span>
        </summary>
        <div style={{ marginTop: '10px' }}>
          <WhalePowerHub />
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
              {t('通知与提醒')}
            </button>
          )}
        </div>
      )}
    </section>
  )
}
