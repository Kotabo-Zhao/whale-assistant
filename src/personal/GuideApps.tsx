import { useEffect, useRef, useState } from 'react'
import { ChevronLeft, ChevronRight, LoaderCircle, Search } from 'lucide-react'
import { useLanguage } from '../i18n'
import type { AccessibilityAutomationState, InstalledApplication, RuntimeBridge } from '../platform/types'

/** The list stays on this device. A user-set verification password is checked by Android. */
export function GuideApps({ bridge, self, done, initialQuery = '' }: {
  bridge: RuntimeBridge; self: string; done: (chosen?: string) => void; initialQuery?: string
}) {
  const en = useLanguage() === 'en'
  const [query, setQuery] = useState(initialQuery)
  const [apps, setApps] = useState<InstalledApplication[]>([])
  const [pages, setPages] = useState([0])
  const offset = pages[pages.length - 1]
  const [more, setMore] = useState<number | null>(null)
  const [selected, select] = useState<InstalledApplication>()
  const [prefs, setPrefs] = useState<AccessibilityAutomationState>()
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [retry, setRetry] = useState(0)
  const [error, setError] = useState<'load' | 'save'>()
  const pending = useRef(false)
  const mounted = useRef(false)

  useEffect(() => {
    mounted.current = true
    return () => { mounted.current = false }
  }, [])

  useEffect(() => {
    let active = true
    setLoading(true)
    setError(undefined)
    const timer = window.setTimeout(() => {
      void Promise.all([bridge.getAccessibilityAutomationState(), bridge.listInstalledApplications(query, offset)])
        .then(([state, page]) => {
          if (!active) return
          setPrefs(state)
          setApps(page.apps.filter(app => app.selectable && app.packageName !== self && !state.alwaysAllowedPackages.includes(app.packageName)))
          setMore(page.nextOffset)
        })
        .catch(() => { if (active) setError('load') })
        .finally(() => { if (active) setLoading(false) })
    }, query && offset === 0 ? 180 : 0)
    return () => { active = false; window.clearTimeout(timer) }
  }, [bridge, offset, query, self, retry])

  const change = async (app: InstalledApplication, removing: boolean, password?: string) => {
    if (pending.current || !prefs) return
    pending.current = true
    setSaving(true)
    setError(undefined)
    try {
      const state = await bridge.getAccessibilityAutomationState()
      if (!mounted.current) return
      if (state.passwordConfigured !== prefs.passwordConfigured || state.allowedPackages.includes(app.packageName) !== removing ||
        state.alwaysAllowedPackages.includes(app.packageName)) throw new Error('Selection changed')
      const next = removing ? state.allowedPackages.filter(name => name !== app.packageName)
        : [...state.allowedPackages, app.packageName]
      const result = await bridge.setAccessibilityAutomationPackages(next, password)
      if (result.allowedPackages.includes(app.packageName) === removing) throw new Error('Selection not saved')
      if (mounted.current) done(removing ? undefined : app.packageName)
    } catch {
      if (mounted.current) setError('save')
    } finally {
      pending.current = false
      if (mounted.current) setSaving(false)
    }
  }

  if (selected && prefs) {
    const removing = prefs.allowedPackages.includes(selected.packageName)
    return <form className="tide-form" onSubmit={event => {
      event.preventDefault()
      const pw = new FormData(event.currentTarget).get('password')
      event.currentTarget.reset()
      void change(selected, removing, typeof pw === 'string' ? pw : undefined)
    }}>
      <p className="tide-detail-title">{selected.label}</p>
      <small>{selected.packageName}</small>
      <p>{removing
        ? (en ? 'Remove access for both screen control and automation?' : '从控屏和自动操作的允许列表中移除这个应用？')
        : (en ? 'Allow Whale to read and operate this app for screen control and automation?' : '允许小鲸在控屏和自动操作时读取并操作这个应用？')}</p>
      {prefs.passwordConfigured && <label>{en ? 'Verification password' : '验证密码'}
        <input name="password" type="password" autoComplete="off" required maxLength={128}/></label>}
      {error && <p role="alert">{en ? 'Couldn’t save. Check this selection and try again.' : '未能保存，请核对应用和验证信息。'}</p>}
      <button className={removing ? 'tide-danger' : 'tide-cta'} disabled={saving}>
        {removing ? (en ? 'Remove' : '移除') : (en ? 'Allow and select' : '允许并选中')}</button>
      <button type="button" className="tide-secondary" onClick={() => { select(undefined); setRetry(n => n + 1) }} disabled={saving}>{en ? 'Cancel' : '取消'}</button>
    </form>
  }

  return <div className="tide-form">
    <label>{en ? 'Choose an app' : '选择应用'}
      <div className="tide-search"><Search size={18}/><input type="search" maxLength={100} disabled={saving}
        placeholder={en ? 'Search apps' : '输入应用名或拼音'} value={query}
        onChange={event => { setQuery(event.target.value); setPages([0]) }}/></div>
    </label>
    <p>{en ? 'Allow adds an app to the list Whale can read and operate for screen control and automation.'
      : '点「允许」后，小鲸可在控屏和自动操作时读取并操作该应用。'}</p>
    {prefs && !prefs.whitelistEnabled && <p>{en ? 'Other automation is unrestricted. This list currently limits screen control only.' : '其他自动操作未开启名单限制，目前这份名单只限制控屏。'}</p>}
    {error && <button type="button" className="tide-note warning" onClick={() => setRetry(n => n + 1)}>
      {error === 'load' ? (en ? 'Could not load apps. Retry' : '读取失败，点此重试') : (en ? 'Check app access. Refresh' : '未能确认权限，点此刷新')}</button>}
    {loading ? <LoaderCircle className="spin" size={20}/>
      : error !== 'load' && <div key={query + offset} className="tide-list tide-apps">
        {!apps.length && <p>{en ? 'No results here' : '这一页没有可选的应用'}</p>}
        {apps.map(item => {
          const allowed = !!prefs?.allowedPackages.includes(item.packageName)
          return <div key={item.packageName} className="guide-app">
            <span className="tide-item">{item.label}<small>{item.packageName}</small></span>
            {allowed && <button type="button" disabled={saving} onClick={() => select(item)}>{en ? 'Remove' : '移除'}</button>}
            <button type="button" className="guide-pick" disabled={saving || !!error} onClick={() => {
              if (allowed) done(item.packageName)
              else if (prefs?.passwordConfigured) select(item)
              else void change(item, false)
            }}>{allowed ? (en ? 'Select' : '选中') : (en ? 'Allow' : '允许')}</button>
          </div>
        })}
        {(more !== null || offset > 0) && <div className="guide-app">
          {offset > 0 && <button type="button" disabled={saving} onClick={() => setPages(prev => prev.slice(0, -1))}>
            <ChevronLeft size={16}/>{en ? 'Previous' : '上一页'}</button>}
          {more !== null && <button type="button" disabled={saving} onClick={() => setPages(prev => [...prev, more])}>
            {en ? 'More' : '下一页'}<ChevronRight size={16}/></button>}
        </div>}
      </div>}
    <button type="button" className="tide-secondary" disabled={saving} onClick={() => done()}>{en ? 'Back' : '返回'}</button>
  </div>
}
