import { useCallback, useEffect, useRef, useState } from 'react'
import { Compass, Hand, LoaderCircle, Square } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { AppView } from '../ui/appNavigation'
import type { RuntimeBridge } from '../platform/types'
import { GuideApps } from './GuideApps'

export function GuideSetup({ bridge, onNavigate, onClose, study = false }: {
  study?: boolean
  bridge: RuntimeBridge; onNavigate: (view: AppView) => void; onClose: () => void
}) {
  const en = useLanguage() === 'en'
  const [assist, allowActions] = useState(false)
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
    }).catch(() => { if (ticket === version.current) setStatus('unavailable') })
  }, [bridge, study])
  useEffect(() => {
    mounted.current = true
    read()
    window.addEventListener('focus', read)
    document.addEventListener('visibilitychange', read)
    return () => {
      mounted.current = false
      invalidate()
      window.removeEventListener('focus', read)
      document.removeEventListener('visibilitychange', read)
    }
  }, [read, invalidate])
  const run = async (stop: boolean) => {
    if (pending) return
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
        : { operation: 'guideStart', mode: assist || study ? 'drive' : 'guide', voice, study })
      if (!result.ok) throw new Error()
      if (mounted.current && stop && study) read()
      else if (mounted.current) onClose()
      else if (!stop) await bridge.companionDashboard({ operation: 'guideStop' })
    } catch {
      if (!mounted.current) return
      read()
      setError(en ? 'Check screen access and try again.' : '请检查屏幕辅助权限后重试。')
    } finally { setPending(false) }
  }
  const openSettings = () => {
    void bridge.openAccessibilitySettings().catch(() => onNavigate('settings-automation-accessibility'))
  }
  if (choosing) return <GuideApps bridge={bridge} self={self} done={() => { choose(false); read() }}/>
  if (status === 'checking') return <LoaderCircle className="spin" size={21}/>
  if (status === 'unavailable') return <div className="tide-form"><p>{en ? 'On Android, Whale can point out buttons in other apps.' : '在 Android 客户端，可以让小鲸帮你找其他应用里的按钮。'}</p></div>
  return <div className="tide-form">
    {active ? <>
      <p>{en ? 'The guide is on. Tap the floating compass in an approved app.' : '随行中。在允许的应用里点悬浮指南针就可以了。'}</p>
      <button type="button" className="tide-danger" disabled={pending} onClick={() => void run(true)}><Square size={15}/>{en ? 'Stop' : '停止随行'}</button>
    </> : status === 'permission' ? <>
      <p>{en ? 'To find buttons in other apps, enable Whale in Accessibility. Then choose which apps it can see.' : '想让小鲸帮你找按钮，先到系统无障碍设置里开启鲸鱼助手，再回来选择允许的应用。'}</p>
      <button type="button" className="tide-cta" onClick={openSettings}><Hand size={18}/>{en ? 'Open Accessibility' : '去系统设置'}</button>
    </> : status === 'missing' && study ? <>
      <p>{en ? 'Install Baicizhan first.' : '没找到百词斩，请先确认已安装。'}</p>
    </> : status === 'packages' && study ? <>
      <p>{en ? 'Select Baicizhan to enable study assistance.' : '请先在允许的应用中选中百词斩。'}</p>
      <button type="button" className="tide-cta" onClick={() => choose(true)}>{en ? 'Choose apps' : '选择百词斩'}</button>
    </> : status === 'packages' ? <>
      <p>{en ? 'Where can Whale help? Only apps you choose will be available.' : '想让小鲸在哪儿帮忙？随行助手只在你选过的应用里工作。'}</p>
      <button type="button" className="tide-cta" onClick={() => choose(true)}>{en ? 'Choose apps' : '选择允许的应用'}</button>
    </> : status === 'ready' && study ? <>
      <p>{en ? 'Tap the floating Study button in Baicizhan. Review the entry or start up to 5 multiple-choice cards. You decide which words you remember.' : '进入百词斩后点悬浮的「背词」。四选一练习确认后最多示范 5 题，记没记住由你自己选。'}</p>
      <button type="button" className="tide-cta" disabled={pending} onClick={() => void run(false)}>
        <Compass size={18}/>{en ? 'Open Baicizhan' : '打开百词斩'}</button>
    </> : status === 'ready' ? <>
      <p>{en ? 'Switch apps, tap the compass and type “find Search”. By default Whale only highlights the button.' : '切换应用后点悬浮指南针，输入“指出搜索”。默认只标出位置，方便你自己点。'}</p>
      <label className="tide-switch">
        <input type="checkbox" checked={assist} onChange={event => allowActions(event.target.checked)}/>
        {en ? 'Allow page turns and taps with review' : '允许翻页，点击前让我确认'}
      </label>
      {assist && <p>{en ? 'In Baicizhan, type “study words” to review and start a 5-card practice round.' : '在百词斩选释义页面输入“背单词”，确认后小鲸可以示范最多 5 题。'}</p>}
      <button type="button" className="tide-cta" disabled={pending} onClick={() => void run(false)}>
        <Compass size={19}/>{en ? 'Start guide' : '开启随行'}</button>
      <details className="tide-more">
        <summary>{en ? 'Apps and options' : '应用和更多选项'}</summary>
        <div className="tide-form">
          <p>{en ? 'No screenshots. Sharing labels with DeepSeek requires your consent. Hold the compass to stop.' : '不截屏。需要 DeepSeek 帮忙时，会先请你确认分享范围。长按指南针即可停止。'}</p>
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
    </> : <>
      <p>{en ? 'Screen control is paused or your screen is locked.' : '手机操作已暂停，或屏幕已锁定。恢复后即可继续。'}</p>
      <button type="button" className="tide-secondary" onClick={read}>{en ? 'Check again' : '重新检查'}</button>
    </>}
    {error && <p role="alert">{error}</p>}
  </div>
}
