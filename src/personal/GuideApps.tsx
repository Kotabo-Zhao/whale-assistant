import { useEffect, useState } from 'react'
import { ChevronRight, LoaderCircle, Search } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { AccessibilityAutomationState, InstalledApplication, RuntimeBridge } from '../platform/types'

/** The app list never enters the chat transcript. The native password guard also applies here. */
export function GuideApps({ bridge, self, done }: { bridge: RuntimeBridge; self: string; done: () => void }) {
  const en = useLanguage() === 'en'
  const [query, setQuery] = useState('')
  const [apps, setApps] = useState<InstalledApplication[]>([])
  const [offset, setOffset] = useState(0)
  const [more, setMore] = useState<number | null>(null)
  const [selected, select] = useState<InstalledApplication>()
  const [prefs, setPrefs] = useState<AccessibilityAutomationState>()
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState(false)

  useEffect(() => {
    let active = true
    setLoading(true)
    setError(false)
    const timer = window.setTimeout(() => {
      void Promise.all([bridge.getAccessibilityAutomationState(), bridge.listInstalledApplications(query, offset)])
        .then(([state, page]) => {
          if (!active) return
          setPrefs(state)
          setApps(page.apps.filter(app => app.selectable && app.packageName !== self && !state.alwaysAllowedPackages.includes(app.packageName)))
          setMore(page.nextOffset)
        })
        .catch(() => { if (active) setError(true) })
        .finally(() => { if (active) setLoading(false) })
    }, query ? 180 : 0)
    return () => { active = false; window.clearTimeout(timer) }
  }, [bridge, offset, query, self])

  if (selected && prefs) {
    const removing = prefs.allowedPackages.includes(selected.packageName)
    return <form className="tide-form" onSubmit={event => {
      event.preventDefault()
      if (saving) return
      const values = new FormData(event.currentTarget)
      const pw = values.get('password')
      event.currentTarget.reset()
      setSaving(true)
      setError(false)
      void bridge.getAccessibilityAutomationState().then(state => {
        if (state.passwordConfigured !== prefs.passwordConfigured || state.allowedPackages.includes(selected.packageName) !== removing)
          throw new Error('The app selection changed')
        const next = removing ? state.allowedPackages.filter(name => name !== selected.packageName)
          : [...state.allowedPackages, selected.packageName]
        return bridge.setAccessibilityAutomationPackages(next, typeof pw === 'string' ? pw : undefined)
      }).then(result => {
        if (result.allowedPackages.includes(selected.packageName) === removing) throw new Error('Selection not saved')
        done()
      }).catch(() => setError(true)).finally(() => setSaving(false))
    }}>
      <p className="tide-detail-title">{selected.label}</p>
      <p>{removing
        ? (en ? 'Remove this app from screen assistance? This also removes it from the automation list.' : '从屏幕辅助的允许列表移除？使用同一列表的自动操作也会受影响。')
        : (en ? 'Allow Whale to read and interact with this app? This also adds it to the automation list.' : '允许小鲸读取并操作这个应用的界面？这也会将它加入自动操作的允许列表。')}</p>
      {!prefs.whitelistEnabled && <p>{en ? 'General automation is unrestricted. This selection only limits the guide.' : '其他自动操作未启用名单限制，此选择只限制随行助手。'}</p>}
      {prefs.passwordConfigured && <label>{en ? 'Verification password' : '验证密码'}
        <input name="password" type="password" autoComplete="off" required maxLength={128}/></label>}
      {error && <p role="alert">{en ? 'Couldn’t save. Check the app and verification password.' : '未保存，请检查应用选择和验证密码。'}</p>}
      <button className={removing ? 'tide-danger' : 'tide-cta'} disabled={saving}>
        {removing ? (en ? 'Remove' : '移除') : (en ? 'Allow this app' : '允许这个应用')}</button>
      <button type="button" className="tide-secondary" onClick={() => { select(undefined); setError(false) }} disabled={saving}>{en ? 'Cancel' : '取消'}</button>
    </form>
  }
  return <div className="tide-form">
    <label>{en ? 'Choose an app' : '选择应用'}
      <div className="tide-search"><Search size={18}/><input type="search" maxLength={100}
        placeholder={en ? 'Search apps' : '输入应用名或拼音'} value={query}
        onChange={event => { setQuery(event.target.value); setOffset(0) }}/></div>
    </label>
    {error ? <p role="alert">{en ? 'Couldn’t load your apps.' : '没能读取应用列表。'}</p>
      : loading ? <LoaderCircle className="spin" size={20}/>
      : <div key={query + offset} className="tide-list tide-apps">
        {!apps.length && <p>{en ? 'No results here' : '这一页没有可选的应用'}</p>}
        {apps.map(item => <button key={item.packageName} type="button" className="tide-row" onClick={() => select(item)}>
          <span className="tide-item">{item.label}
            {apps.some(other => other !== item && other.label === item.label) && <small>{item.packageName}</small>}
          </span>
          {prefs?.allowedPackages.includes(item.packageName) && <small>{en ? 'Allowed' : '已允许'}</small>}
          <ChevronRight size={17}/></button>)}
        {more !== null && <button type="button" className="tide-row" onClick={() => setOffset(more)}>{en ? 'Next apps' : '下一页'}</button>}
        {offset > 0 && <button type="button" className="tide-row" onClick={() => setOffset(0)}>{en ? 'First page' : '回到开头'}</button>}
      </div>}
    <button type="button" className="tide-secondary" onClick={done}>{en ? 'Back' : '返回'}</button>
  </div>
}
