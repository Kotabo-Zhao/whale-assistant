import type { PartyMemberRole } from '../chat/agentParty'
import type { InterfaceStyle } from '../theme'

export type PartyAnimState = 'working' | 'queued' | 'alert' | 'done' | 'failed'

interface AgentRoleAvatarProps {
  role: PartyMemberRole
  style: InterfaceStyle
  state: PartyAnimState
  accent: string
}

/**
 * 5 职阶 × 4 主题专属角色形象与状态动画组件：
 * - pixel：16×16 crispEdges 复古 RPG 像素精灵（星象军师 / 魔导学者 / 炼金工匠 / 圣光骑士 / 星海冒险者）
 * - cute：软萌 Q 版圆润渐变萌系小人 + 职阶道具
 * - phantom：女神异闻录 5 怪盗团红黑斜切波普剪影 + 白色面具与明黄星芒
 * - simple：静奢极简双色几何职阶徽章
 */
export function AgentRoleAvatar({ role, style, state, accent }: AgentRoleAvatarProps) {
  if (style === 'pixel') {
    return (
      <svg
        className={`whale-role-avatar is-style-pixel is-role-${role} is-state-${state}`}
        width="34"
        height="34"
        viewBox="0 0 16 16"
        shapeRendering="crispEdges"
        aria-hidden="true"
      >
        {role === 'planner' && (
          <g className="wra-body">
            {/* 星象尖顶帽 */}
            <rect x="7" y="1" width="2" height="1" fill="#1e2d6b" />
            <rect x="6" y="2" width="4" height="1" fill="#29408f" />
            <rect x="5" y="3" width="6" height="1" fill="#29408f" />
            <rect x="3" y="4" width="10" height="1" fill={accent} />
            {/* 脸与眼 */}
            <rect x="5" y="5" width="6" height="4" fill="#ffe4c4" />
            <rect x="6" y="6" width="1" height="2" fill="#16214d" />
            <rect x="9" y="6" width="1" height="2" fill="#16214d" />
            {/* 星纹法袍 */}
            <rect x="4" y="9" width="8" height="5" fill="#253b87" />
            <rect x="7" y="9" width="2" height="5" fill={accent} />
            <rect x="5" y="14" width="2" height="1" fill="#141e46" />
            <rect x="9" y="14" width="2" height="1" fill="#141e46" />
            {/* 悬浮星杖 */}
            <g className="wra-prop">
              <rect x="13" y="5" width="1" height="8" fill="#c99a45" />
              <rect x="12" y="3" width="3" height="2" fill="#fff4b8" />
              <rect x="13" y="2" width="1" height="1" fill={accent} />
            </g>
          </g>
        )}

        {role === 'researcher' && (
          <g className="wra-body">
            {/* 学者帽与蓝发 */}
            <rect x="4" y="2" width="8" height="2" fill="#1b4d7a" />
            <rect x="3" y="4" width="10" height="1" fill="#4696d8" />
            {/* 脸与圆框眼镜 */}
            <rect x="5" y="5" width="6" height="4" fill="#ffe6cc" />
            <rect x="5" y="6" width="2" height="2" fill="#0d2340" />
            <rect x="9" y="6" width="2" height="2" fill="#0d2340" />
            <rect x="5" y="6" width="1" height="1" fill="#a8e4ff" />
            <rect x="9" y="6" width="1" height="1" fill="#a8e4ff" />
            <rect x="7" y="6" width="2" height="1" fill="#68b7f5" />
            {/* 学者披风 */}
            <rect x="4" y="9" width="8" height="5" fill="#1f5c8a" />
            <rect x="6" y="10" width="4" height="3" fill="#e6f4ff" />
            <rect x="5" y="14" width="2" height="1" fill="#112b4a" />
            <rect x="9" y="14" width="2" height="1" fill="#112b4a" />
            {/* 悬浮魔导书 */}
            <g className="wra-prop">
              <rect x="12" y="7" width="3" height="4" fill={accent} />
              <rect x="13" y="8" width="1" height="2" fill="#ffffff" />
            </g>
          </g>
        )}

        {role === 'operator' && (
          <g className="wra-body">
            {/* 工匠帽与铜护目镜 */}
            <rect x="4" y="2" width="8" height="2" fill="#8f4a19" />
            <rect x="4" y="4" width="8" height="2" fill="#d97724" />
            <rect x="5" y="4" width="2" height="2" fill="#fef08a" />
            <rect x="9" y="4" width="2" height="2" fill="#fef08a" />
            {/* 脸 */}
            <rect x="5" y="6" width="6" height="3" fill="#ffdfc0" />
            <rect x="6" y="7" width="1" height="1" fill="#3b1d08" />
            <rect x="9" y="7" width="1" height="1" fill="#3b1d08" />
            {/* 工装围裙 */}
            <rect x="4" y="9" width="8" height="5" fill="#b45309" />
            <rect x="6" y="9" width="4" height="4" fill="#fde68a" />
            <rect x="5" y="14" width="2" height="1" fill="#451a03" />
            <rect x="9" y="14" width="2" height="1" fill="#451a03" />
            {/* 炼金扳手/锤 */}
            <g className="wra-prop">
              <rect x="12" y="4" width="3" height="2" fill="#e2e8f0" />
              <rect x="13" y="6" width="1" height="6" fill={accent} />
            </g>
          </g>
        )}

        {role === 'verifier' && (
          <g className="wra-body">
            {/* 银羽头盔 */}
            <rect x="7" y="1" width="2" height="2" fill={accent} />
            <rect x="4" y="3" width="8" height="2" fill="#cbd5e1" />
            <rect x="5" y="5" width="6" height="4" fill="#ffe4c9" />
            <rect x="6" y="6" width="1" height="2" fill="#0f3d2e" />
            <rect x="9" y="6" width="1" height="2" fill="#0f3d2e" />
            {/* 圣骑铠甲 */}
            <rect x="4" y="9" width="8" height="5" fill="#157347" />
            <rect x="6" y="9" width="4" height="4" fill="#e2e8f0" />
            <rect x="5" y="14" width="2" height="1" fill="#0b3b24" />
            <rect x="9" y="14" width="2" height="1" fill="#0b3b24" />
            {/* 翠绿圣光盾 */}
            <g className="wra-prop">
              <rect x="11" y="7" width="4" height="5" fill={accent} />
              <rect x="12" y="8" width="2" height="3" fill="#ffffff" />
              <rect x="12" y="12" width="2" height="1" fill={accent} />
            </g>
          </g>
        )}

        {role === 'general' && (
          <g className="wra-body">
            {/* 探险帽 */}
            <rect x="5" y="2" width="6" height="2" fill="#4338ca" />
            <rect x="3" y="4" width="10" height="1" fill={accent} />
            {/* 脸 */}
            <rect x="5" y="5" width="6" height="4" fill="#ffe6cc" />
            <rect x="6" y="6" width="1" height="2" fill="#1e1b4b" />
            <rect x="9" y="6" width="1" height="2" fill="#1e1b4b" />
            {/* 探险斗篷 */}
            <rect x="4" y="9" width="8" height="5" fill="#4f46e5" />
            <rect x="6" y="10" width="4" height="3" fill="#e0e7ff" />
            <rect x="5" y="14" width="2" height="1" fill="#1e1b4b" />
            <rect x="9" y="14" width="2" height="1" fill="#1e1b4b" />
            {/* 星光提灯 */}
            <g className="wra-prop">
              <rect x="12" y="7" width="3" height="3" fill="#fef08a" />
              <rect x="13" y="6" width="1" height="1" fill="#94a3b8" />
            </g>
          </g>
        )}
      </svg>
    )
  }

  if (style === 'simple') {
    return (
      <svg
        className={`whale-role-avatar is-style-simple is-role-${role} is-state-${state}`}
        width="32"
        height="32"
        viewBox="0 0 32 32"
        fill="none"
        aria-hidden="true"
      >
        <rect x="3" y="3" width="26" height="26" rx="6" stroke="currentColor" strokeOpacity="0.16" strokeWidth="1.2" />
        {role === 'planner' && (
          <g className="wra-prop" stroke={accent} strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
            <circle cx="16" cy="16" r="8.5" strokeOpacity="0.45" />
            <path d="M16 7.5V24.5M7.5 16H24.5" strokeOpacity="0.45" />
            <polygon points="16,10 19.5,16 16,22 12.5,16" fill={accent} fillOpacity="0.22" />
          </g>
        )}
        {role === 'researcher' && (
          <g className="wra-prop" stroke={accent} strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
            <circle cx="14.5" cy="14.5" r="5.8" fill={accent} fillOpacity="0.14" />
            <path d="M19 19L23.5 23.5" />
            <path d="M12.5 13.5H16.5" strokeOpacity="0.8" />
          </g>
        )}
        {role === 'operator' && (
          <g className="wra-prop" stroke={accent} strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
            <circle cx="16" cy="16" r="4.5" fill={accent} fillOpacity="0.16" />
            <path d="M16 8.5V11M16 21V23.5M8.5 16H11M21 16H23.5M10.7 10.7L12.5 12.5M19.5 19.5L21.3 21.3M21.3 10.7L19.5 12.5M12.5 19.5L10.7 21.3" />
          </g>
        )}
        {role === 'verifier' && (
          <g className="wra-prop" stroke={accent} strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
            <path d="M16 8L22.5 10.8V16.2C22.5 20 19.8 22.8 16 24.2C12.2 22.8 9.5 20 9.5 16.2V10.8L16 8Z" fill={accent} fillOpacity="0.16" />
            <path d="M13 16.2L15.2 18.4L19.4 13.8" />
          </g>
        )}
        {role === 'general' && (
          <g className="wra-prop" stroke={accent} strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
            <path d="M16 8.5L18.2 13.8L23.5 16L18.2 18.2L16 23.5L13.8 18.2L8.5 16L13.8 13.8L16 8.5Z" fill={accent} fillOpacity="0.18" />
          </g>
        )}
      </svg>
    )
  }

  if (style === 'phantom') {
    return (
      <svg
        className={`whale-role-avatar is-style-phantom is-role-${role} is-state-${state}`}
        width="34"
        height="34"
        viewBox="0 0 32 32"
        fill="none"
        aria-hidden="true"
      >
        <g className="wra-body">
          {/* P5 倾斜红黑剪贴徽章底 */}
          <polygon points="3,6 28,2 30,26 5,30" fill="#0a0a0e" />
          <polygon points="5,7.8 26.2,4.4 27.8,24.4 6.8,27.8" fill="#e60012" />
          <polygon points="5,18 27,10 27.8,24.4 6.8,27.8" fill="#0a0a0e" opacity="0.34" />
          {/* 怪盗白面具 */}
          <polygon points="7,13 16,15.5 25,13 22.8,20.2 16,18 9.2,20.2" fill="#ffffff" stroke="#0a0a0e" strokeWidth="1.6" />
          <polygon points="10.2,15.5 14.5,16.5 13.8,18.2 10.8,17.6" fill="#0a0a0e" />
          <polygon points="21.8,15.5 17.5,16.5 18.2,18.2 21.2,17.6" fill="#0a0a0e" />
          <circle cx="12.4" cy="16.8" r="0.9" fill="#ffe600" />
          <circle cx="19.6" cy="16.8" r="0.9" fill="#ffe600" />
          {/* 职阶明黄波普星标 */}
          <g className="wra-prop">
            {role === 'planner' && <polygon points="24,2 25.4,5.6 29.2,5.8 26.2,8 27.2,11.6 24,9.5 20.8,11.6 21.8,8 18.8,5.8 22.6,5.6" fill="#ffe600" stroke="#0a0a0e" strokeWidth="1.1" />}
            {role === 'researcher' && <polygon points="24,4 28,8.5 24,13 20,8.5" fill="#ffe600" stroke="#0a0a0e" strokeWidth="1.2" />}
            {role === 'operator' && <polygon points="21,4 28,4 24,12 19,12" fill="#ffe600" stroke="#0a0a0e" strokeWidth="1.2" />}
            {role === 'verifier' && <polygon points="24,3 28.5,5.2 27.5,10.5 24,13 20.5,10.5 19.5,5.2" fill="#ffe600" stroke="#0a0a0e" strokeWidth="1.2" />}
            {role === 'general' && <polygon points="24,3 25.5,7 29.5,7.5 26.5,10 27.5,13.5 24,11.4 20.5,13.5 21.5,10 18.5,7.5 22.5,7" fill="#ffffff" stroke="#0a0a0e" strokeWidth="1.1" />}
          </g>
        </g>
      </svg>
    )
  }

  // cute：Q 版圆润矢量萌系角色
  const ink = '#1e293b'
  const strokeW = 1.2

  return (
    <svg
      className={`whale-role-avatar is-style-${style} is-role-${role} is-state-${state}`}
      width="34"
      height="34"
      viewBox="0 0 32 32"
      fill="none"
      aria-hidden="true"
    >
      <g className="wra-body">
        {/* 头部与萌系腮红 */}
        <circle cx="15" cy="17" r="7.5" fill="#fff4eb" stroke={ink} strokeWidth={strokeW} />
        <circle cx="12.2" cy="17.2" r="1.2" fill={ink} />
        <circle cx="17.8" cy="17.2" r="1.2" fill={ink} />
        <ellipse cx="10.4" cy="19.2" rx="1.4" ry="0.8" fill="#fda4af" fillOpacity="0.7" />
        <ellipse cx="19.6" cy="19.2" rx="1.4" ry="0.8" fill="#fda4af" fillOpacity="0.7" />
        <path d="M13.6 19.6Q15 20.8 16.4 19.6" stroke={ink} strokeWidth="1.1" strokeLinecap="round" />

        {/* 职阶专属头饰与道具 */}
        {role === 'planner' && (
          <>
            <path d="M8.5 12.2L15 4.5L21.5 12.2Z" fill={accent} stroke={ink} strokeWidth={strokeW} strokeLinejoin="round" />
            <g className="wra-prop">
              <path d="M25.5 7.5L26.5 10L29 11L26.5 12L25.5 14.5L24.5 12L22 11L24.5 10Z" fill="#fde047" stroke={ink} strokeWidth="0.9" />
            </g>
          </>
        )}
        {role === 'researcher' && (
          <>
            <rect x="9.8" y="15.2" width="4.5" height="3.8" rx="1.9" stroke={accent} strokeWidth="1.4" fill="#e0f2fe" fillOpacity="0.4" />
            <rect x="15.7" y="15.2" width="4.5" height="3.8" rx="1.9" stroke={accent} strokeWidth="1.4" fill="#e0f2fe" fillOpacity="0.4" />
            <path d="M14.3 17H15.7" stroke={accent} strokeWidth="1.3" />
            <path d="M9 11.2Q15 7 21 11.2" fill={accent} stroke={ink} strokeWidth={strokeW} />
            <g className="wra-prop">
              <rect x="22.5" y="15" width="6" height="7.5" rx="1.5" fill={accent} stroke={ink} strokeWidth="1.1" />
              <path d="M24.2 17.6H26.8M24.2 20H26.2" stroke="#ffffff" strokeWidth="1.1" strokeLinecap="round" />
            </g>
          </>
        )}
        {role === 'operator' && (
          <>
            <rect x="8.5" y="9.2" width="13" height="4.2" rx="2.1" fill={accent} stroke={ink} strokeWidth={strokeW} />
            <circle cx="12.2" cy="11.3" r="1.6" fill="#fef08a" stroke={ink} strokeWidth="1" />
            <circle cx="17.8" cy="11.3" r="1.6" fill="#fef08a" stroke={ink} strokeWidth="1" />
            <g className="wra-prop">
              <circle cx="25.5" cy="18.5" r="3.4" fill={accent} stroke={ink} strokeWidth="1.2" />
              <circle cx="25.5" cy="18.5" r="1.2" fill="#ffffff" />
            </g>
          </>
        )}
        {role === 'verifier' && (
          <>
            <path d="M9 11.5C10.5 7.5 19.5 7.5 21 11.5Z" fill="#cbd5e1" stroke={ink} strokeWidth={strokeW} />
            <path d="M15 5.5L16.8 8.8H13.2Z" fill={accent} stroke={ink} strokeWidth="1" />
            <g className="wra-prop">
              <path d="M25.2 14L29 15.6V19C29 21.3 27.3 23 25.2 23.8C23.1 23 21.4 21.3 21.4 19V15.6L25.2 14Z" fill={accent} stroke={ink} strokeWidth="1.2" />
              <path d="M23.6 18.8L24.8 20L27 17.5" stroke="#ffffff" strokeWidth="1.3" strokeLinecap="round" strokeLinejoin="round" />
            </g>
          </>
        )}
        {role === 'general' && (
          <>
            <path d="M9 11.6Q15 6.5 21 11.6Z" fill={accent} stroke={ink} strokeWidth={strokeW} />
            <g className="wra-prop">
              <circle cx="25.5" cy="15.5" r="3" fill="#fde047" stroke={ink} strokeWidth="1.1" />
              <circle cx="25.5" cy="15.5" r="1.2" fill="#ffffff" />
            </g>
          </>
        )}
      </g>
    </svg>
  )
}
