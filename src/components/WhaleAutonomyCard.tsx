import { useEffect, useRef, useState } from 'react'
import { Capacitor } from '@capacitor/core'
import { Bell, Accessibility, BookOpen, ChevronRight, Sparkles } from 'lucide-react'
import { t, useLanguage } from '../i18n'
import { runtimeBridge } from '../platform/native'
import { TaskProgressOptions, VoiceOptions } from './AssistantExtras'
import type { CompanionQuickSettings } from '../platform/types'
import { AUTONOMY_PRESETS, type AutonomyPresetId } from '../ui/whaleUiPreferences'

const STORAGE_KEY = 'whale.autonomyPreset.v1'
const shortcutNames: Record<AutonomyPresetId, string> = {
  fluent: '全部开启', balanced: '工具与记忆', strict: '全部关闭',
}

type MasterSwitchKey = 'masterPetFullAccess' | 'masterMemoryAndRag' | 'masterProactiveAndNotify'

const MASTER_SWITCHES: Array<{ key: MasterSwitchKey; title: string; hint: string }> = [
  {
    key: 'masterPetFullAccess',
    title: '工具自动执行',
    hint: '对话和桌宠可直接用工具，减少确认。',
  },
  {
    key: 'masterMemoryAndRag',
    title: '记忆与资料',
    hint: '模型可读写资料，记住聊天里的偏好。',
  },
  {
    key: 'masterProactiveAndNotify',
    title: '主动提醒',
    hint: '模型可读取日历和通知，主动提醒你。',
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

type MasterState = Record<MasterSwitchKey, boolean> & Pick<CompanionQuickSettings, 'partialMemory' | 'partialProactive'>

function partial(state: MasterState, key: MasterSwitchKey) {
  return key === 'masterMemoryAndRag' ? state.partialMemory : key === 'masterProactiveAndNotify' ? state.partialProactive : false
}

function readMasterState(snapshot: CompanionQuickSettings): MasterState {
  return {
    partialMemory: snapshot.partialMemory,
    partialProactive: snapshot.partialProactive,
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

function matchingPreset(flags: MasterState) {
  if (flags.partialMemory || flags.partialProactive) return
  return AUTONOMY_PRESETS.find(preset =>
    MASTER_SWITCHES.every(({ key }) => PRESET_MASTER_FLAGS[preset.id][key] === flags[key]))
}

export interface WhaleAutonomyCardProps {
  more?: () => void
  requested?: AutonomyPresetId
  onOpenMemory?: () => void
  onOpenOverlay?: () => void
  onOpenAccessibility?: () => void
  onOpenNotifications?: () => void
}

export function WhaleAutonomyCard({
  more,
  requested,
  onOpenMemory,
  onOpenOverlay,
  onOpenAccessibility,
  onOpenNotifications,
}: WhaleAutonomyCardProps) {
  const en = useLanguage() === 'en'
  const writing = useRef(false)
  const generation = useRef(0)
  const [masters, setMasters] = useState<MasterState | null>(null)
  const [attempt, retry] = useState(0)
  const [syncState, setSyncState] = useState<'idle' | 'saving' | 'saved' | 'error'>('idle')
  useEffect(() => {
    let active = true
    const read = () => {
      if (writing.current || document.hidden) return
      const id = ++generation.current
      void Promise.resolve()
        .then(() => runtimeBridge.getCompanionQuickSettings())
        .then(snapshot => {
          if (active && id === generation.current) {
            setMasters(readMasterState(snapshot))
            setSyncState('idle')
          }
        })
        .catch(() => {
          if (active && id === generation.current) { setMasters(null); setSyncState('error') }
        })
    }
    read()
    window.addEventListener('whale:ui-refresh', read)
    document.addEventListener('visibilitychange', read)
    return () => {
      active = false
      window.removeEventListener('whale:ui-refresh', read)
      document.removeEventListener('visibilitychange', read)
    }
  }, [attempt])

  // A preset is just a shortcut. Native settings may have changed independently
  // or may overlap, so a saved preset name cannot stand in for actual permissions.
  const activeAutonomy = masters && matchingPreset(masters)

  const applySettings = async (keys: MasterSwitchKey[], desired: Record<MasterSwitchKey, boolean>) => {
    if (!masters || writing.current) return
    writing.current = true
    generation.current++
    setSyncState('saving')
    try {
      let latest = masters
      const batch = keys.length === MASTER_SWITCHES.length && matchingPreset(desired)
      if (batch && runtimeBridge.setCompanionPreset) {
        latest = readMasterState(await runtimeBridge.setCompanionPreset(batch.id))
      } else {
        for (const key of keys) {
          latest = readMasterState(await runtimeBridge.setCompanionQuickSetting(key, desired[key]))
        }
      }
      setMasters(latest)
      const matches = keys.every(key => !partial(latest, key) && latest[key] === desired[key])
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
    } finally { writing.current = false }
  }

  return (
    <section className="whale-autonomy-card" data-compact={!!more} aria-label={t('执行与权限模式')}>
      <div className="whale-autonomy-head">
        <strong>{t('小鲸能做什么')}</strong>
        {syncState === 'saving' && <span role="status">{t('同步中…')}</span>}
        {syncState === 'saved' && <span role="status">{Capacitor.isNativePlatform() ? t('已生效') : en ? 'Preview' : '仅预览'}</span>}
        {more && <button type="button" className="assist-more" onClick={more}>{en ? 'More' : '更多'}<ChevronRight size={15}/></button>}
      </div>
      {!masters && (syncState === 'error'
        ? <button type="button" onClick={() => { setSyncState('idle'); retry(n => n + 1) }}>{t('权限读取失败，点此重试')}</button>
        : <p role="status">{t('正在读取权限…')}</p>)}
      {masters && <>
        {syncState === 'error' && <p role="alert">{t('上次更改未能确认，请检查开关状态。')}</p>}
        {!more && <>
        {requested && requested !== activeAutonomy?.id && syncState === 'idle' && <p className="whale-autonomy-desc" role="status">
          {en ? 'Select to apply' : '点选即可应用'} · {t(shortcutNames[requested])}
        </p>}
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
        {!activeAutonomy && <p className="whale-autonomy-desc">{t('已单独设置，以下方开关为准。')}</p>}
        </>}
        <div className="whale-master-switches" aria-label={t('核心权限总开关')}>
          {MASTER_SWITCHES.map(item => (
            <label key={item.key} className="whale-master-row">
              <span className="whale-master-copy">
                <strong>{t(item.title)}{partial(masters, item.key) && <em>{en ? 'Partial' : '部分开启'}</em>}</strong>
                <small>{partial(masters, item.key)
                  ? (en ? 'Some features are active. Turn off to disable the group.' : '已单独设置，关闭可停用整组。')
                  : t(item.hint)}</small>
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
      {!more && <>
      <TaskProgressOptions/>
      <VoiceOptions/>
      {(onOpenOverlay || onOpenAccessibility || onOpenNotifications || onOpenMemory) && (
        <div className="whale-perm-shortcuts" aria-label={t('系统权限快捷授权')}>
          {onOpenMemory && <button type="button" className="whale-perm-chip" onClick={onOpenMemory}>
            <BookOpen size={14}/>{t('打开记忆')}
          </button>}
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
      </>}
    </section>
  )
}
