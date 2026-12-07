import { useEffect, useState } from 'react'
import { t } from '../i18n'

type Metrics = {
  notifications?: Record<string, number>
  notificationsDismissed?: number
  notificationsOpened?: number
  unsolicitedMessages?: number
  firstAckP50Ms?: number
  nonUrgentSent?: number
}

type Activity = { id?: string; what?: string; at?: number }

export interface QuietOverview {
  metrics?: Metrics
  activity?: Activity[]
}

function sentCount(metrics: Metrics | undefined): number {
  if (!metrics?.notifications) return metrics?.nonUrgentSent ?? 0
  return Object.values(metrics.notifications).reduce((sum, value) => sum + (typeof value === 'number' ? value : 0), 0)
}

/** 设置首页上的本地打扰指标。读失败时只说明读不到，不用警报角色打断页面。 */
export function QuietDayCard({ load }: { load: () => Promise<QuietOverview | null> }) {
  const [overview, setOverview] = useState<QuietOverview | null>(null)
  const [failed, setFailed] = useState(false)

  useEffect(() => {
    let live = true
    void load().then(value => {
      if (!live) return
      setOverview(value)
      setFailed(false)
    }).catch(() => {
      if (live) setFailed(true)
    })
    return () => { live = false }
  }, [load])

  const metrics = overview?.metrics
  const activity = Array.isArray(overview?.activity) ? overview.activity.slice(0, 5) : []
  const sent = sentCount(metrics)
  const dismissed = metrics?.notificationsDismissed ?? 0
  const opened = metrics?.notificationsOpened ?? 0
  const ack = metrics?.firstAckP50Ms ?? 0

  return (
    <section className="quiet-day-card" aria-labelledby="quiet-day-title">
      <h2 id="quiet-day-title" className="quiet-day-title">{t('这周的安静程度')}</h2>
      {failed ? <p className="quiet-day-empty">{t('无法读取本地记录。')}</p> : (
        <>
          <p className="quiet-day-metrics">
            {t('今天的通知')} {sent}
            {' · '}{t('划掉未点开')} {dismissed}
            {' · '}{t('点开')} {opened}
            {' · '}{t('主动开口')} {metrics?.unsolicitedMessages ?? 0}
            {ack > 0 ? ` · ${t('首个回应')} ${Math.round(ack / 1000)}s` : ''}
          </p>
          <h3 className="quiet-day-subhead">{t('安静记录')}</h3>
          {activity.length === 0 ? <p className="quiet-day-empty">{t('还没有记录。它安静做事时会出现在这里。')}</p> : (
            <ul className="quiet-day-list">
              {activity.map(item => <li className="quiet-day-item" key={item.id ?? item.what}>{item.what}</li>)}
            </ul>
          )}
        </>
      )}
    </section>
  )
}
