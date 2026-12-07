import type { InterfaceStyle } from '../theme'

export type AgentStatusCategory =
  | 'thinking'
  | 'reasoning'
  | 'analyzing'
  | 'code'
  | 'web'
  | 'file'
  | 'memory'
  | 'tasks'
  | 'phone'
  | 'worker'

interface AgentStatusIconProps {
  style: InterfaceStyle
  category: string
}

function normalizeCategory(raw: string): AgentStatusCategory {
  if (
    raw === 'reasoning' ||
    raw === 'analyzing' ||
    raw === 'code' ||
    raw === 'web' ||
    raw === 'file' ||
    raw === 'memory' ||
    raw === 'tasks' ||
    raw === 'phone' ||
    raw === 'worker'
  ) {
    return raw
  }
  return 'thinking'
}

/**
 * 4 套主题 × 拟人化灵动表情状态动画（眨眼、腮红、微浮呼吸、扫视眼神、思绪气泡/水花）：
 * - cute（鲸鱼娘）：会眨眼、轻晃呼吸、带腮红与状态小动作的 Q 版小鲸鱼
 * - usagi（乌萨奇）：会晃长兔耳、眨豆豆眼、带腮红与小表情的 Q 版乌萨奇
 * - pixel（像素）：16-bit 会眨眼吐水花的像素小鲸鱼（crispEdges）
 * - simple（极简）：克制但有呼吸感与轻眨双眸的极简拟人光点
 */
export function AgentStatusIcon({ style, category }: AgentStatusIconProps) {
  const cat = normalizeCategory(category)
  const cls = `grok-vec-svg is-${style} is-${cat}`

  if (style === 'pixel') {
    const isScan = cat === 'web' || cat === 'phone' || cat === 'memory'
    const isWork = cat === 'code' || cat === 'file' || cat === 'worker'
    return (
      <svg className={cls} viewBox="0 0 24 24" width="24" height="24" shapeRendering="crispEdges" aria-hidden="true">
        {/* 顶上跃动像素水花 / 灵感星 */}
        <rect className="gv-fill gv-float-1" x="9" y="2" width="2" height="2" />
        <rect className="gv-fill gv-float-2" x="13" y="2" width="2" height="2" />
        <rect className="gv-fill gv-dot-2" x="11" y="4" width="2" height="2" />
        {/* 16-bit 像素小鲸鱼身体 */}
        <g className="gv-bob">
          <rect className="gv-fill" x="5" y="7" width="12" height="2" />
          <rect className="gv-fill" x="3" y="9" width="16" height="8" />
          <rect className="gv-fill" x="5" y="17" width="12" height="2" />
          {/* 轻摆小尾巴 */}
          <rect className="gv-fill gv-rock" x="19" y="11" width="2" height="4" />
          <rect className="gv-fill gv-rock" x="21" y="9" width="2" height="2" />
          <rect className="gv-fill gv-rock" x="21" y="15" width="2" height="2" />
          {/* 拟人眨眼 / 扫视像素眼 */}
          <g className={isScan ? 'gv-eye-scan' : 'gv-blink-eye'}>
            <rect fill="#0b081a" x="7" y="11" width="2" height="3" />
            <rect fill="#0b081a" x="13" y="11" width="2" height="3" />
          </g>
          {/* 小腮红 */}
          <rect fill="#ff8dc4" x="5" y="14" width="2" height="1" opacity="0.9" />
          <rect fill="#ff8dc4" x="15" y="14" width="2" height="1" opacity="0.9" />
          {/* 工作态小嘴/专注光 */}
          {isWork && <rect fill="#44c97e" x="10" y="14" width="2" height="1" />}
        </g>
      </svg>
    )
  }

  if (style === 'usagi') {
    const isScan = cat === 'web' || cat === 'phone' || cat === 'memory'
    const isThinking = cat === 'thinking' || cat === 'reasoning'
    return (
      <svg className={cls} viewBox="0 0 24 24" width="24" height="24" aria-hidden="true">
        <g className="gv-bob">
          {/* 轻晃的长兔耳 */}
          <g className="gv-ear-l">
            <path className="gv-main" d="M8.8 10.6C7.6 6.2 8.2 2.8 9.8 2.8C11.1 2.8 11.4 6.2 10.9 10.2" fill="none" strokeWidth="1.7" strokeLinecap="round" />
          </g>
          <g className="gv-ear-r">
            <path className="gv-main" d="M15.2 10.6C16.4 6.2 15.8 2.8 14.2 2.8C12.9 2.8 12.6 6.2 13.1 10.2" fill="none" strokeWidth="1.7" strokeLinecap="round" />
          </g>
          {/* 圆润兔兔脸 */}
          <ellipse className="gv-main" cx="12" cy="15.2" rx="6.6" ry="5.4" fill="none" strokeWidth="1.7" />
          {/* 会眨眼/扫视的豆豆眼 */}
          <g className={isScan ? 'gv-eye-scan' : 'gv-blink-eye'}>
            <circle className="gv-fill" cx="9.6" cy="14.6" r="1.15" />
            <circle className="gv-fill" cx="14.4" cy="14.6" r="1.15" />
          </g>
          {/* 暖粉腮红 */}
          <ellipse fill="#ff94b2" cx="7.6" cy="16.2" rx="1.25" ry="0.7" opacity="0.72" />
          <ellipse fill="#ff94b2" cx="16.4" cy="16.2" rx="1.25" ry="0.7" opacity="0.72" />
          {/* 软萌小嘴巴 */}
          <path className="gv-main" d="M11 16.4Q12 17.3 13 16.4" fill="none" strokeWidth="1.35" strokeLinecap="round" />
        </g>
        {/* 思绪小金星 */}
        {isThinking ? (
          <path className="gv-fill gv-float-1" d="M19.8 3.6L20.3 5L21.7 5.5L20.3 6L19.8 7.4L19.3 6L17.9 5.5L19.3 5Z" />
        ) : (
          <circle className="gv-fill gv-float-2" cx="19.8" cy="6.2" r="1.3" />
        )}
      </svg>
    )
  }

  if (style === 'cute') {
    const isScan = cat === 'web' || cat === 'phone' || cat === 'memory'
    const isWork = cat === 'code' || cat === 'file' || cat === 'worker' || cat === 'analyzing'
    return (
      <svg className={cls} viewBox="0 0 24 24" width="24" height="24" aria-hidden="true">
        {/* 拟人小气泡 / 灵感水花 */}
        <circle className="gv-fill gv-float-1" cx="10.2" cy="4.4" r="1.15" />
        <circle className="gv-fill gv-float-2" cx="13.8" cy="3.5" r="1.45" />
        {/* 会呼吸轻浮的 Q 版小鲸鱼 */}
        <g className="gv-bob">
          {/* 圆滚滚鲸鱼身体 */}
          <path
            className="gv-main"
            d="M4.2 14.2C4.2 10.2 7.2 7.6 11.4 7.6C15.2 7.6 17.6 9.8 18.2 12.8C19.6 12.6 20.6 11.6 21.2 10.4C21.6 12.1 21 13.7 19.6 14.6C20.8 15.2 21.4 16.4 21 17.6C19.8 17 18.8 16.2 18.1 15.5C17 17.9 14.4 19.2 11.1 19.2C6.9 19.2 4.2 17.2 4.2 14.2Z"
            fill="none"
            strokeWidth="1.75"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
          {/* 会眨眼/左右张望的萌眼 */}
          <g className={isScan ? 'gv-eye-scan' : 'gv-blink-eye'}>
            <circle className="gv-fill" cx="8.6" cy="13.4" r="1.2" />
            <circle className="gv-fill" cx="13.6" cy="13.4" r="1.2" />
          </g>
          {/* 樱花粉小腮红 */}
          <ellipse fill="#ff8bc0" cx="6.8" cy="15.2" rx="1.2" ry="0.68" opacity="0.78" />
          <ellipse fill="#ff8bc0" cx="15.4" cy="15.2" rx="1.2" ry="0.68" opacity="0.78" />
          {/* 微笑 / 专注小表情 */}
          {isWork ? (
            <path className="gv-main" d="M10.1 15.6H12.1" fill="none" strokeWidth="1.4" strokeLinecap="round" />
          ) : (
            <path className="gv-main" d="M10 15.4Q11.1 16.6 12.2 15.4" fill="none" strokeWidth="1.4" strokeLinecap="round" />
          )}
        </g>
      </svg>
    )
  }

  // simple（极简·拟人双眸呼吸圆核，克制而有生命力）
  const isScan = cat === 'web' || cat === 'phone' || cat === 'memory'
  return (
    <svg className={cls} viewBox="0 0 24 24" width="22" height="22" aria-hidden="true">
      <g className="gv-bob">
        <circle className="gv-soft" cx="12" cy="12" r="8.2" fill="none" strokeWidth="1.5" />
        <g className={isScan ? 'gv-eye-scan' : 'gv-blink-eye'}>
          <circle className="gv-fill" cx="9.2" cy="11.6" r="1.35" />
          <circle className="gv-fill" cx="14.8" cy="11.6" r="1.35" />
        </g>
        <path className="gv-main" d="M9.8 14.8Q12 16.2 14.2 14.8" fill="none" strokeWidth="1.4" strokeLinecap="round" />
      </g>
    </svg>
  )
}
