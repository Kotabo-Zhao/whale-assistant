import { useCallback, useEffect, useRef, useState } from 'react'
import { ChevronRight, Compass, Hand, LoaderCircle, MousePointer2, Square, Zap } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { AppView } from '../ui/appNavigation'
import type { RuntimeBridge } from '../platform/types'
import { GuideApps } from './GuideApps'

import { exactApp, launchTargets, type GuideRequest, type LaunchTarget } from './guideRequest'

type Mode = 'guide' | 'review' | 'quick'

export function GuideSetup({ bridge, onNavigate, onClose, study = false, lookup, started }: {
  lookup?: GuideRequest
  started?: () => void
  study?: boolean
  bridge: RuntimeBridge; onNavigate: (view: AppView) => void; onClose: () => void
}) {
  const en = useLanguage() === 'en'
  const [apps, setApps] = useState<LaunchTarget[]>([])
  const [target, setTarget] = useState('')
  const [label, setLabel] = useState(lookup?.label ?? '')
  const firstRead = useRef(!!lookup)
  const changedTarget = useRef(false)
  const submitting = useRef(false)
  const [voice, allowVoice] = useState(false)
  const [status, setStatus] = useState('checking')
  const [active, setActive] = useState(false)
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const [choosing, choose] = useState(false)
  const [self, setSelf] = useState('')
  const [count, setCount] = useState(0)
  const [message, setMessage] = useState('')
  const version = useRef(0)
  const mounted = useRef(false)
  const invalidate = useCallback(() => { version.current++ }, [])
  const read = useCallback(() => {
    if (document.hidden) return
    const ticket = ++version.current
    void bridge.companionDashboard({ operation: 'guideStatus', study }).then(result => {
      if (ticket !== version.current) return
      setStatus(typeof result.status === 'string' ? result.status : 'unavailable')
      setActive(result.active === true)
      setSelf(typeof result.self === 'string' ? result.self : '')
      setCount(Number(result.allowed || 0))
      const targets = launchTargets(result.apps)
      setApps(targets)
      const match = lookup && !changedTarget.current ? exactApp(targets, lookup.app)?.packageName : undefined
      setTarget(previous => targets.some(app => app.packageName === previous) ? previous : match ?? '')
    }).catch(() => {
      if (ticket !== version.current) return
      setStatus('unavailable')
      setActive(false)
      setApps([])
      setTarget('')
    })
  }, [bridge, study, lookup])
  useEffect(() => {
    if (status !== 'reconnecting') return
    const checks = [800, 2000, 5000].map(delay => window.setTimeout(read, delay))
    return () => checks.forEach(check => window.clearTimeout(check))
  }, [status, read])

  useEffect(() => {
    mounted.current = true
    read()
    window.addEventListener('focus', read)
    const visible = () => {
      if (document.hidden) { firstRead.current = false; invalidate() }
      else read()
    }
    document.addEventListener('visibilitychange', visible)
    return () => {
      mounted.current = false
      invalidate()
      window.removeEventListener('focus', read)
      document.removeEventListener('visibilitychange', visible)
    }
  }, [read, invalidate])
  const run = useCallback(async (mode: Mode | 'stop' | 'lookup') => {
    if (mode === 'lookup' && (!target || !label.trim())) return
    const stop = mode === 'stop'
    if (submitting.current) return
    submitting.current = true
    invalidate()
    setPending(true)
    setError('')
    try {
      if (!stop && voice && !(await bridge.requestRecordAudioPermission?.())?.granted) {
        allowVoice(false)
        setError(en ? 'Microphone unavailable. You can still type.' : '暂时不能录音，仍然可以打字。')
        return
      }
      if (!mounted.current) return
      const result = await bridge.companionDashboard(stop ? { operation: 'guideStop' }
        : { operation: 'guideStart', mode: mode !== 'guide' || study ? 'drive' : 'guide', voice, study,
            ...(!study && mode === 'quick' && { quickNavigation: true }),
            ...(!study && target && { launchPackage: target }),
            ...(mode === 'lookup' && { findLabel: label.trim() }) })
      if (result.status === 'invalidLabel') {
        if (mounted.current) setError(en ? 'Use a short, public button label.' : '请只填写页面上的普通按钮名称。')
        return
      }
      if (!result.ok) throw new Error()
      if (mounted.current && !stop) started?.()
      if (mounted.current && stop && study) read()
      else if (mounted.current) onClose()
      else if (!stop) await bridge.companionDashboard({ operation: 'guideStop' })
    } catch {
      if (!mounted.current) return
      read()
      setError(en ? 'Check screen access and try again.' : '请检查屏幕辅助权限后重试。')
    } finally { submitting.current = false; setPending(false) }
  }, [bridge, en, label, onClose, read, started, study, target, voice, invalidate])

  // Only an explicit composer submission may launch an exact, already approved app.
  // Returning from permission settings or selecting a package never starts a lookup.
  useEffect(() => {
    if (!firstRead.current || status === 'checking') return
    firstRead.current = false
    if (!study && status === 'ready' && !active && lookup && !document.hidden &&
        target && exactApp(apps, lookup.app)?.packageName === target && label === lookup.label) {
      void run('lookup')
    }
  }, [status, active, lookup, study, apps, target, label, run])

  const openSettings = () => {
    void bridge.openAccessibilitySettings().catch(() => onNavigate('settings-automation-accessibility'))
  }
  const launchLabel = apps.find(app => app.packageName === target)?.label
  const start = (mode: Mode, Icon: typeof Compass, title: string, hint: string) =>
    <button type="button" disabled={pending} onClick={() => void run(mode)}>
      <Icon size={19} aria-hidden="true"/><span><strong>{title}</strong><small>{hint}</small></span>
      <ChevronRight size={17} aria-hidden="true"/>
    </button>
  const firstPick = !active && status === 'packages' && !study
  if (choosing || firstPick) return <GuideApps bridge={bridge} self={self} initialQuery={lookup?.app} done={chosen => {
    choose(false)
    if (firstPick && !chosen) { onClose(); return }
    if (chosen) {
      changedTarget.current = true
      setTarget(chosen)
      setStatus('checking')
    }
    read()
  }}/>
  if (status === 'checking') return <LoaderCircle className="spin" size={21}/>
  if (status === 'unavailable') return <div className="tide-form"><p>{en ? 'On Android, Whale can point out buttons in other apps.' : '在 Android 客户端，可以让小鲸帮你找其他应用里的按钮。'}</p></div>
  return <div className="tide-form">
    {active ? <>
      <p>{en ? 'The guide is on. Tap the floating compass in an approved app.' : '随行中。在允许的应用里点悬浮指南针就可以了。'}</p>
      <button type="button" className="tide-danger" disabled={pending} onClick={() => void run('stop')}><Square size={15}/>{en ? 'Stop' : '停止随行'}</button>
    </> : status === 'reconnecting' ? <>
      <p role="status">{en ? 'Accessibility is on. Waiting for Whale to connect.' : '无障碍已开启，正在等小鲸连接。'}</p>
      <button type="button" className="tide-cta" onClick={read}>{en ? 'Check again' : '重新检查'}</button>
      <p>{en ? 'If it stays disconnected, turn Whale off and back on in Accessibility.' : '如果一直没连上，可以去系统设置里关闭再开启鲸鱼助手。'}</p>
      <button type="button" className="tide-secondary" onClick={openSettings}>{en ? 'Open Accessibility' : '去系统设置'}</button>
    </> : status === 'permission' ? <>
      <p>{en ? 'To find buttons in other apps, enable Whale in Accessibility. Then choose which apps it can see.' : '想让小鲸帮你找按钮，先到系统无障碍设置里开启鲸鱼助手，再回来选择允许的应用。'}</p>
      <button type="button" className="tide-cta" onClick={openSettings}><Hand size={18}/>{en ? 'Open Accessibility' : '去系统设置'}</button>
    </> : status === 'missing' && study ? <>
      <p>{en ? 'Install Baicizhan first.' : '没找到百词斩，请先确认已安装。'}</p>
    </> : status === 'packages' && study ? <>
      <p>{en ? 'Select Baicizhan to enable study assistance.' : '请先在允许的应用中选中百词斩。'}</p>
      <button type="button" className="tide-cta" onClick={() => choose(true)}>{en ? 'Choose apps' : '选择百词斩'}</button>
    </> : status === 'ready' && study ? <>
      <p>{en ? 'Tap the floating Study button in Baicizhan. Review the entry or start up to 5 multiple-choice cards. You decide which words you remember.' : '进入百词斩后点悬浮的「背词」。四选一练习确认后最多示范 5 题，记没记住由你自己选。'}</p>
      <button type="button" className="tide-cta" disabled={pending} onClick={() => void run('review')}>
        <Compass size={18}/>{en ? 'Open Baicizhan' : '打开百词斩'}</button>
    </> : status === 'ready' ? <>
      <label>{en ? 'Where to start' : '从哪里开始'}
        <select value={target} disabled={pending} onChange={event => {
          changedTarget.current = true
          if (event.target.value === '+') choose(true)
          else setTarget(event.target.value)
        }}>
          <option value="">{lookup ? (en ? 'Select app' : '选择应用') : en ? 'I’ll switch apps' : '我自己切换应用'}</option>
          {apps.map(app => <option key={app.packageName} value={app.packageName}>
            {apps.some(other => app.packageName !== other.packageName && app.label === other.label)
              ? app.label + ' · ' + app.packageName : app.label}
          </option>)}
          <option value="+">{en ? 'Choose another app…' : '选择其他应用…'}</option>
        </select>
      </label>
      {lookup && !launchLabel && <>
        <p>{en ? 'Choose which app to use for “' + lookup.app + '”.' : '请选择“' + lookup.app + '”对应的应用。'}</p>
        <button type="button" className="tide-secondary" onClick={() => choose(true)}>{en ? 'Find app' : '查找应用'}</button>
      </>}
      {(launchLabel || lookup) && <label>{en ? 'Button to find' : '帮我找'}
        <input type="text" autoComplete="off" placeholder={en ? 'Optional button name' : '按钮名称，可留空'} maxLength={40}
          value={label} disabled={pending} onChange={event => { setLabel(event.target.value); setError('') }}/>
      </label>}
      {label.trim() && (lookup || launchLabel) ? <>
        <button type="button" className="tide-cta" disabled={pending || !target} onClick={() => void run('lookup')}>
          <Compass size={18}/>{pending ? (en ? 'Opening…' : '正在打开…') : en ? 'Open and highlight' : '打开并标出位置'}
        </button>
        <p>{en ? 'Whale will highlight the button. You can ask it to turn pages or stop at any time.' : '小鲸只标出位置。需要翻页时再点悬浮指南针，长按即可停止。'}</p>
      </> : <>
      <div className="guide-modes" role="group" aria-label={en ? 'Start guide' : '开启随行'}>
        {start('quick', Zap, en ? 'Start screen control' : '开始帮我操作', en
          ? 'Turn pages and tap unique navigation buttons like Search. Review other taps.'
          : '直接翻页、点击唯一的搜索或首页等导航按钮。其他点击先预览。')}
        {start('guide', Compass, en ? 'Just point' : '只标出位置', en
          ? 'Show me where to tap. I’ll do the rest.' : '告诉我按钮在哪，由我自己点。')}
      </div>
      <p>{en ? 'Tap the floating compass to give a command. Hold to stop.' : '点悬浮指南针输入指令，长按停止。'}</p>
      <details className="tide-more">
        <summary>{en ? 'Apps and options' : '应用和更多选项'}</summary>
        <div className="tide-form">
          <p>{en ? 'No screenshots. Sharing labels with DeepSeek requires your consent. Hold the compass to stop.' : '不截屏。需要 DeepSeek 帮忙时，会先请你确认分享范围。长按指南针即可停止。'}</p>
          <div className="guide-modes">
            {start('review', MousePointer2, en ? 'Start with tap previews' : '每次点击前先让我看', en
              ? 'Turn pages directly. Preview even simple navigation taps.' : '翻页直接执行，导航点击也需确认。')}
          </div>
          <label className="tide-switch">
            <input type="checkbox" checked={voice} onChange={event => allowVoice(event.target.checked)}/>
            {en ? 'Voice drafts for this session' : '本次允许用语音输入'}
          </label>
          {voice && <p>{en ? 'System speech recognition may go online. Review the text before sending.' : '系统语音识别可能联网。文字可以改，点发送才会执行。'}</p>}
          <button type="button" className="tide-secondary" onClick={() => choose(true)}>
            {en ? 'Allowed apps' : '允许的应用'} · {count}</button>
          <button type="button" className="tide-secondary" onClick={() => {
            void bridge.companionDashboard({ operation: 'addMemoryTile', kind: 'guide' }).then(result => {
              setMessage(en ? 'Check your Android Quick Settings tiles.' : typeof result.message === 'string' ? result.message : '请查看系统快捷设置。')
            }).catch(() => setMessage(en ? 'Add the tile from Quick Settings.' : '可以在系统快捷设置里手动添加。'))
          }}>{en ? 'Add to Quick Settings' : '添加到系统快捷设置'}</button>
          {message && <p role="status">{message}</p>}
        </div>
      </details>
      </>}
    </> : <>
      <p>{en ? 'Screen control is paused or your screen is locked.' : '手机操作已暂停，或屏幕已锁定。恢复后即可继续。'}</p>
      <button type="button" className="tide-secondary" onClick={read}>{en ? 'Check again' : '重新检查'}</button>
    </>}
    {error && <p role="alert">{error}</p>}
  </div>
}
