import { useEffect, useRef, useState } from 'react'
import { Mic } from 'lucide-react'
import { t, useLanguage } from '../i18n'
import { ApiKeyInput } from './ApiKeyInput'
import { runtimeBridge } from '../platform/native'
import type { WhaleVoiceConfig } from '../platform/types'

type Display = { nativeNotif: boolean; floatingIsland: boolean }
const displayKeys: (keyof Display)[] = ['nativeNotif', 'floatingIsland']

async function progressDisplay(patch?: Partial<Display>): Promise<Display> {
  const result = await runtimeBridge.companionDashboard({ operation: 'liveIslandPrefs', ...patch })
  if (result.ok === false || typeof result.nativeNotif !== 'boolean' || typeof result.floatingIsland !== 'boolean') {
    throw new Error('Missing display state')
  }
  return { nativeNotif: result.nativeNotif, floatingIsland: result.floatingIsland }
}

export function TaskProgressOptions() {
  const en = useLanguage() === 'en'
  const [prefs, setPrefs] = useState<Display>()
  const [open, setOpen] = useState(false)
  const [failed, setFailed] = useState(false)
  const [loading, setLoading] = useState(false)
  const pending = useRef(false)

  async function update(key?: keyof Display) {
    if (pending.current) return
    pending.current = true
    setLoading(true)
    setFailed(false)
    try {
      const value = key && prefs ? !prefs[key] : undefined
      const next = await progressDisplay(key ? { [key]: value } : undefined)
      setPrefs(next)
      if (key && next[key] !== value) setFailed(true)
    } catch {
      setFailed(true)
      // A bridge interruption can happen after the native write.
      if (key) setPrefs(await progressDisplay().catch(() => undefined))
    } finally {
      pending.current = false
      setLoading(false)
    }
  }

  return <details className="whale-voice-box whale-collapsible" onToggle={event => {
    const next = event.currentTarget.open
    setOpen(next)
    if (next) void update()
  }}>
    <summary>{t('任务进度显示')}</summary>
    {open && <div className="whale-island-quickbar" aria-busy={loading}>
      {prefs && <div className="whale-island-quickbar-chips">
        {displayKeys.map(key => <button key={key} type="button" disabled={loading}
          className={'whale-island-chip' + (prefs[key] ? ' is-on' : '')} aria-pressed={prefs[key]}
          onClick={() => { void update(key) }}>
          <span aria-hidden="true">{prefs[key] ? '● ' : '○ '}</span>
          {key === 'nativeNotif' ? t('系统实况通知') : en ? 'Floating status' : '顶部悬浮进度'}
        </button>)}
      </div>}
      {!prefs && loading && <p role="status">{en ? 'Loading…' : '正在读取…'}</p>}
      {failed && <div role="alert">{en ? 'Could not verify display settings.' : '暂时无法确认显示设置。'}
        <button type="button" className="whale-perm-chip" onClick={() => void update()}>{en ? 'Retry' : '重试'}</button>
      </div>}
    </div>}
  </details>
}

type PetSize = { minDp: number; maxDp: number; sizeDp: number }

// While dragging, render immediately. Only one native request can be in flight,
// and only the most recent unsent position matters.
function PetSizeSlider() {
  const en = useLanguage() === 'en'
  const [size, setSize] = useState<PetSize>()
  const [failed, setFailed] = useState(false)
  const [attempt, retry] = useState(0)
  const pending = useRef<number | null>(null)
  const writing = useRef(false)
  const confirmed = useRef(0)

  useEffect(() => {
    let active = true
    if (!runtimeBridge.getPetSize) return
    void runtimeBridge.getPetSize().then(next => {
      if (active && Number.isFinite(next.sizeDp) && next.maxDp > next.minDp) {
        confirmed.current = next.sizeDp
        setSize(next)
      }
    }).catch(() => { if (active) setFailed(true) })
    return () => { active = false }
  }, [attempt])

  async function adjust(sizeDp: number) {
    if (!size || !runtimeBridge.setPetSize) return
    setSize({ ...size, sizeDp })
    setFailed(false)
    pending.current = sizeDp
    if (writing.current) return
    writing.current = true
    try {
      while (pending.current !== null) {
        const next = pending.current
        pending.current = null
        try {
          const result = await runtimeBridge.setPetSize(next)
          if (!result.ok || !Number.isFinite(result.sizeDp)) throw new Error('Pet size was not saved')
          confirmed.current = result.sizeDp
          if (pending.current === null) setSize({ ...size, sizeDp: result.sizeDp })
        } catch {
          if (pending.current === null) {
            const stored = await runtimeBridge.getPetSize?.().catch(() => undefined)
            if (stored && Number.isFinite(stored.sizeDp)) confirmed.current = stored.sizeDp
            if (pending.current === null) {
              setSize({ ...size, sizeDp: confirmed.current })
              setFailed(true)
            }
          }
        }
      }
    } finally { writing.current = false }
  }

  if (!runtimeBridge.setPetSize) return null
  return <>
    {size && <label className="whale-size-slider-row">
      <span>{en ? 'Pet size' : '桌宠大小'}</span>
      <input type="range" min={size.minDp} max={size.maxDp} step={1} value={size.sizeDp}
        aria-label={t('桌宠大小无级调节')} onChange={event => { void adjust(Number(event.target.value)) }}/>
      <output>{size.sizeDp}</output>
    </label>}
    {failed && <p role="alert">{en ? 'Could not verify pet size.' : '暂时无法确认桌宠大小。'}
      {!size && <button type="button" onClick={() => { setFailed(false); retry(n => n + 1) }}>{en ? 'Retry' : '重试'}</button>}
    </p>}
  </>
}

export function VoiceOptions() {
  const en = useLanguage() === 'en'
  const [voice, setVoice] = useState<WhaleVoiceConfig>()
  const [key, setKey] = useState('')
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)
  const [loaded, setLoaded] = useState(false)
  const [review, setReview] = useState(() => {
    try { return window.localStorage.getItem('whale.voice.review') === '1' } catch { return true }
  })
  useEffect(() => {
    if (!loaded || !runtimeBridge.getVoiceConfig) return
    let active = true
    void runtimeBridge.getVoiceConfig().then(cfg => { if (active) setVoice(cfg) })
      .catch(() => { if (active) setMessage(en ? 'Could not load voice settings.' : '暂时无法读取语音配置。') })
    return () => { active = false }
  }, [loaded, en])

  async function saveKey() {
    if (!key.trim() || busy || !runtimeBridge.saveVoiceConfig) return
    setBusy(true)
    setMessage('')
    try {
      const next = await runtimeBridge.saveVoiceConfig({ apiKey: key.trim() })
      if (!next.configured) throw new Error('Missing voice configuration')
      setKey('')
      setVoice(next)
      setMessage(t('语音配置已保存'))
    } catch { setMessage(t('未能保存，请重试')) } finally { setBusy(false) }
  }

  async function selectEngine(asrEngine: 'auto' | 'tinyasr') {
    if (busy || !runtimeBridge.saveVoiceConfig) return
    setBusy(true)
    setMessage(asrEngine === 'tinyasr' ? (en ? 'Downloading and verifying Chinese model…' : '正在下载并校验中文模型（约 38 MB）…') : '')
    try {
      const next = await runtimeBridge.saveVoiceConfig({ asrEngine })
      if (next.asrEngine !== asrEngine || (asrEngine === 'tinyasr' && !next.tinyAsrReady)) throw new Error('Unexpected engine state')
      setVoice(next)
      setMessage(en ? 'Voice engine saved.' : '语音引擎已保存。')
    } catch { setMessage(en ? 'Could not install or switch engine. Check connection and storage, then retry.' : '安装或切换失败，请检查网络和存储后重试。') }
    finally { setBusy(false) }
  }

  async function requestMic() {
    if (busy || !runtimeBridge.requestRecordAudioPermission) return
    setBusy(true)
    setMessage('')
    try {
      const permission = await runtimeBridge.requestRecordAudioPermission()
      if (permission.granted) setVoice(prev => prev && { ...prev, hasRecordPermission: true })
      else setMessage(en ? 'Microphone access is off.' : '麦克风权限未开启。')
    } catch { setMessage(en ? 'Could not check microphone permission.' : '未能确认麦克风权限。') }
    finally { setBusy(false) }
  }
  return <details className="whale-voice-box whale-collapsible" onToggle={event => {
    if (event.currentTarget.open) setLoaded(true)
    else setKey('')
  }}>
    <summary>{t('语音和桌宠大小')}</summary>
    {loaded && <div className="tide-voice-options">
      <label className="review-voice">
        <input type="checkbox" checked={review} onChange={event => {
          try {
            localStorage.setItem('whale.voice.review', event.target.checked ? '1' : '0')
            setReview(event.target.checked)
            setMessage('')
          } catch { setMessage(t('未能保存，请重试')) }
        }}/>
        {t('语音转写后先编辑')}
      </label>
      <PetSizeSlider/>
      {runtimeBridge.saveVoiceConfig ? <>
        {voice?.tinyAsrAvailable && <div className="whale-voice-row">
          <label>{en ? 'Speech recognition' : '语音识别引擎'}
            <select aria-label={en ? 'Speech recognition engine' : '语音识别引擎'} disabled={busy}
              value={voice.asrEngine ?? 'auto'} onChange={event => void selectEngine(event.target.value as 'auto' | 'tinyasr')}>
              <option value="auto">{en ? 'Existing (system / cloud)' : '原有模式（系统 / 云端）'}</option>
              <option value="tinyasr">{en ? 'TinyASR Chinese (offline)' : 'TinyASR 中文（离线）'}</option>
            </select>
          </label>
          <span>{voice.tinyAsrReady ? (en ? 'Model installed' : '模型已安装') : (en ? 'Download ~38 MB once' : '首次下载约 38 MB')}</span>
        </div>}
        <div className="whale-voice-row">
          <ApiKeyInput allowPaste showMask={false} value={key} disabled={busy}
            ariaLabel={en ? 'Voice API key' : '语音 API Key'} maxLength={512}
            placeholder={voice?.configured ? (en ? 'Configured · enter to replace' : '已配置，输入新密钥可更换') : 'SiliconFlow API Key'}
            onValueChange={setKey}/>
          <button type="button" className="whale-perm-chip" disabled={busy || !key.trim()}
            onClick={() => void saveKey()}>{en ? 'Save' : '保存'}</button>
        </div>
        <button type="button" className="whale-perm-chip" disabled={!voice || busy || voice.hasRecordPermission}
          onClick={() => void requestMic()}>
          <Mic size={13} aria-hidden="true" />
          {voice?.hasRecordPermission ? t('麦克风已授权') : t('授予麦克风权限')}
        </button>
      </> : <p>{en ? 'Voice and pet controls are available on Android.' : '在安卓应用中可设置语音和桌宠大小。'}</p>}
      {message && <span role="status">{message}</span>}
    </div>}
  </details>
}
