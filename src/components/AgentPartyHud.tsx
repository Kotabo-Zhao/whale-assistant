import { useState, type CSSProperties } from 'react'
import idleStripUrl from '../assets/pixel-sprites/whale-maid-idle-4.webp'
import writingStripUrl from '../assets/pixel-sprites/whale-maid-writing-4.webp'
import celebrateStripUrl from '../assets/pixel-sprites/whale-maid-celebrate-4.webp'
import { localizeWorkLine } from '../chat/workingStatus'
import { inferPartyRole, type PartyMemberItem, type PartyMemberRole } from '../chat/agentParty'
import { t, useLanguage } from '../i18n'
import { useInterfaceStyle } from '../theme'

interface AgentPartyHudProps {
  members: PartyMemberItem[]
  onReply: (member: PartyMemberItem) => void
  onStop: (member: PartyMemberItem) => void
  onStopAll?: () => void
}

const ROLE_META: Record<PartyMemberRole, { labelKey: string; accent: string; code: string }> = {
  planner: { labelKey: '军师', accent: '#d8b467', code: 'PLN' },
  researcher: { labelKey: '学者', accent: '#7ec2ff', code: 'RSC' },
  operator: { labelKey: '工匠', accent: '#f29e4c', code: 'OPR' },
  verifier: { labelKey: '圣骑', accent: '#5ee0a0', code: 'VRF' },
  general: { labelKey: '协作者', accent: '#c4b5fd', code: 'ALY' },
}

function RoleEmblem({ role, accent }: { role: PartyMemberRole; accent: string }) {
  return (
    <svg
      className="whale-party-role-icon"
      width="10"
      height="10"
      viewBox="0 0 10 10"
      shapeRendering="crispEdges"
      aria-hidden="true"
    >
      {role === 'planner' && (
        <>
          <rect x="4" y="1" width="2" height="8" fill={accent} />
          <rect x="1" y="4" width="8" height="2" fill={accent} />
          <rect x="3" y="3" width="4" height="4" fill="#fff4cc" />
        </>
      )}
      {role === 'researcher' && (
        <>
          <rect x="2" y="1" width="6" height="8" fill={accent} />
          <rect x="3" y="2" width="4" height="6" fill="#0d1b4a" />
          <rect x="4" y="3" width="2" height="2" fill="#ffffff" />
        </>
      )}
      {role === 'operator' && (
        <>
          <rect x="3" y="1" width="4" height="2" fill={accent} />
          <rect x="1" y="3" width="8" height="4" fill={accent} />
          <rect x="3" y="7" width="4" height="2" fill={accent} />
          <rect x="4" y="4" width="2" height="2" fill="#090c1f" />
        </>
      )}
      {role === 'verifier' && (
        <>
          <rect x="2" y="1" width="6" height="5" fill={accent} />
          <rect x="3" y="6" width="4" height="2" fill={accent} />
          <rect x="4" y="8" width="2" height="1" fill={accent} />
          <rect x="4" y="3" width="2" height="3" fill="#ffffff" />
        </>
      )}
      {role === 'general' && (
        <>
          <rect x="4" y="1" width="2" height="2" fill={accent} />
          <rect x="2" y="3" width="6" height="4" fill={accent} />
          <rect x="4" y="7" width="2" height="2" fill={accent} />
          <rect x="4" y="4" width="2" height="2" fill="#ffffff" />
        </>
      )}
    </svg>
  )
}

function formatElapsed(sec?: number): string {
  if (typeof sec !== 'number' || !Number.isFinite(sec) || sec <= 0) return ''
  if (sec < 60) return `${Math.floor(sec)}s`
  const m = Math.floor(sec / 60)
  const s = Math.floor(sec % 60)
  return `${m}m${s < 10 ? '0' : ''}${s}s`
}

/**
 * 多 Agent 协作小队动画状态栏（RPG Party HUD）：
 * - 以 4 帧像素精灵实时演绎每位后台 Agent 队员的工作态（施法/待命/告警/庆功）；
 * - 区分军师/学者/工匠/圣骑角色徽章、ATB 蓄力条、轮次耗时与共享黑板交接键；
 * - 兼容全部四套主题，在 pixel 主题下自动呈现经典 16-Bit JRPG 编队状态窗。
 */
export function AgentPartyHud({ members, onReply, onStop, onStopAll }: AgentPartyHudProps) {
  useLanguage()
  const style = useInterfaceStyle()
  const [collapsed, setCollapsed] = useState(false)

  if (members.length === 0) return null

  const runningCount = members.filter(m => m.status === 'running').length
  const attentionCount = members.filter(m => Boolean(m.attention) || m.status === 'attention').length
  const isPixel = style === 'pixel'

  return (
    <div
      className={`whale-worker-strip whale-party-hud${isPixel ? ' is-pixel-party' : ''}${collapsed ? ' is-collapsed' : ''}`}
      role="status"
      aria-live="polite"
    >
      <div className="whale-party-bar-head">
        <span className="whale-party-bar-title">
          <span className={`whale-party-live-gem${attentionCount > 0 ? ' is-alert' : ''}`} aria-hidden="true" />
          <span>{isPixel ? `PARTY · ${runningCount}/${Math.max(3, members.length)}` : t('多 Agent 协作小队')}</span>
          <span className="whale-party-count-badge">
            {members.length}
          </span>
        </span>
        <div className="whale-party-head-actions">
          {onStopAll && runningCount > 0 && (
            <button
              type="button"
              className="whale-worker-capsule-btn whale-party-stopall-btn"
              onClick={onStopAll}
            >
              {t('全部停止')}
            </button>
          )}
          <button
            type="button"
            className="whale-party-toggle-btn"
            onClick={() => setCollapsed(prev => !prev)}
            aria-expanded={!collapsed}
          >
            {collapsed ? t('展开队员') : t('收起')}
          </button>
        </div>
      </div>

      {!collapsed && (
        <div className="whale-party-grid">
          {members.map(member => {
            const role = member.role ?? inferPartyRole(undefined, member.title, member.step)
            const meta = ROLE_META[role]
            const isAlert = Boolean(member.attention) || member.status === 'attention' || member.status === 'blocked'
            const isDone = member.status === 'completed' || member.status === 'done'
            const isQueued = member.status === 'queued'
            const isWorking = !isAlert && !isDone && !isQueued

            const spriteUrl = isDone ? celebrateStripUrl : (isWorking ? writingStripUrl : idleStripUrl)
            const animState = isAlert ? 'alert' : isDone ? 'done' : isQueued ? 'queued' : 'working'
            const elapsedText = formatElapsed(member.elapsedSec)
            const roundText = typeof member.round === 'number' && member.round > 0 ? `R${member.round}` : ''
            const telemetry = [roundText, elapsedText].filter(Boolean).join(' · ')

            return (
              <div
                key={member.id}
                className={`whale-worker-capsule whale-party-member is-${animState}`}
                style={{ '--party-role-accent': meta.accent } as CSSProperties}
              >
                <div className="whale-party-sprite-stage" aria-hidden="true">
                  <span
                    className={`whale-party-sprite is-${animState}`}
                    style={{ backgroundImage: `url(${spriteUrl})` }}
                  />
                  {isAlert && <span className="whale-party-alert-mark">!</span>}
                  {isWorking && <span className="whale-party-cast-spark" />}
                  {isDone && <span className="whale-party-done-star">★</span>}
                </div>

                <div className="whale-party-member-info">
                  <div className="whale-party-member-top">
                    <span className="whale-party-role-chip">
                      <RoleEmblem role={role} accent={meta.accent} />
                      <span>{isPixel ? meta.code : t(meta.labelKey)}</span>
                    </span>
                    <span className="whale-party-member-name" title={member.title}>
                      {member.title}
                    </span>
                    {telemetry && <span className="whale-party-telemetry">{telemetry}</span>}
                  </div>

                  <div className="whale-party-member-status">
                    {isAlert ? (
                      <span className="whale-party-status-text is-alert">
                        {t('待确认')}：{member.attention}
                      </span>
                    ) : isDone ? (
                      <span className="whale-party-status-text is-done">{t('已回传黑板')}</span>
                    ) : isQueued ? (
                      <span className="whale-party-status-text is-queued">{t('排队待命')}</span>
                    ) : (
                      <span className="whale-party-status-text">
                        {member.step ? localizeWorkLine(member.step) : t('正在协作处理')}
                      </span>
                    )}
                  </div>

                  <div className="whale-party-gauge-row" aria-hidden="true">
                    <span className={`whale-party-atb-track is-${animState}`}>
                      <i />
                    </span>
                    {member.handoffKey && (
                      <span className="whale-party-board-tag" title={member.handoffKey}>
                        #{member.handoffKey.split('/').pop()}
                      </span>
                    )}
                  </div>
                </div>

                <div className="whale-party-member-actions">
                  {isAlert && (
                    <button
                      type="button"
                      className="whale-worker-capsule-btn is-primary"
                      onClick={() => onReply(member)}
                    >
                      {t('去回复')}
                    </button>
                  )}
                  {!isDone && (
                    <button
                      type="button"
                      className="whale-worker-capsule-btn"
                      aria-label={`停止任务 ${member.title}`}
                      onClick={() => onStop(member)}
                    >
                      {t('停止')}
                    </button>
                  )}
                </div>
              </div>
            )
          })}
        </div>
      )}
    </div>
  )
}
