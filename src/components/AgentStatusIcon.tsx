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
    const isWork = cat === 'code' || cat === 'file' || cat === 'worker'
    return (
      <svg className={cls} viewBox="0 0 24 24" width="24" height="24" shapeRendering="crispEdges" aria-hidden="true">
        {/* 天野星芒点阵 */}
        <rect className="gv-float-1" fill="#f5e2a6" x="4" y="3" width="2" height="2" />
        <rect className="gv-float-2" fill="#9fd3ff" x="18" y="4" width="2" height="2" />
        {/* 最终幻想 16-bit 切面水晶 */}
        <g className="gv-bob">
          <rect fill="#090c1f" x="11" y="2" width="2" height="2" />
          <rect fill="#090c1f" x="9" y="4" width="6" height="2" />
          <rect fill="#090c1f" x="7" y="6" width="10" height="4" />
          <rect fill="#090c1f" x="6" y="10" width="12" height="4" />
          <rect fill="#090c1f" x="7" y="14" width="10" height="4" />
          <rect fill="#090c1f" x="9" y="18" width="6" height="2" />
          <rect fill="#090c1f" x="11" y="20" width="2" height="2" />
          {/* 左上高光面 */}
          <rect fill="#dff2ff" x="10" y="5" width="2" height="7" />
          <rect fill="#9fd3ff" x="8" y="8" width="2" height="4" />
          {/* 右上星蓝面 */}
          <rect fill="#9fd3ff" x="12" y="5" width="2" height="7" />
          <rect fill="#385bc2" x="14" y="8" width="2" height="4" />
          {/* 下半部深钴阴影面 */}
          <rect fill="#385bc2" x="8" y="12" width="4" height="5" />
          <rect fill="#1b3180" x="12" y="12" width="4" height="5" />
          <rect fill="#14276e" x="10" y="17" width="4" height="2" />
          {/* 天野金辉中心微光 / 魔导脉冲 */}
          <rect fill={isWork ? '#f5e2a6' : '#ffffff'} x="10" y="7" width="2" height="2" />
        </g>
      </svg>
    )
  }

  if (style === 'phantom') {
    const isScan = cat === 'web' || cat === 'phone' || cat === 'memory'
    return (
      <svg className={cls} viewBox="0 0 24 24" width="24" height="24" aria-hidden="true">
        <g className="gv-bob">
          {/* P5 绯红锯齿五角星底纹 */}
          <polygon points="12,1.5 14.8,8 22,8.2 16.4,12.8 18.6,19.8 12,15.8 5.4,19.8 7.6,12.8 2,8.2 9.2,8" fill="#e60012" stroke="#0a0a0e" strokeWidth="1.4" />
          {/* 怪盗团白色尖翼面具 */}
          <polygon points="3.2,8.8 12,11.2 20.8,8.8 18.2,15.6 12,13.6 5.8,15.6" fill="#ffffff" stroke="#0a0a0e" strokeWidth="1.5" strokeLinejoin="miter" />
          {/* 锐利黑红眼瞳 */}
          <g className={isScan ? 'gv-eye-scan' : 'gv-blink-eye'}>
            <polygon points="6.6,10.8 10.6,11.8 9.8,13.5 7.2,13" fill="#0a0a0e" />
            <polygon points="17.4,10.8 13.4,11.8 14.2,13.5 16.8,13" fill="#0a0a0e" />
            <circle cx="8.8" cy="12.2" r="0.85" fill="#e60012" />
            <circle cx="15.2" cy="12.2" r="0.85" fill="#e60012" />
          </g>
        </g>
        {/* 预告信明黄星芒 */}
        <polygon className="gv-float-1" points="20,2 21,4.2 23.2,4.5 21.4,6 21.9,8.2 20,7 18.1,8.2 18.6,6 16.8,4.5 19,4.2" fill="#ffe600" stroke="#0a0a0e" strokeWidth="0.9" />
      </svg>
    )
  }

  if (style === 'cute') {
    const isScan = cat === 'web' || cat === 'phone' || cat === 'memory'
    const isWork = cat === 'code' || cat === 'file' || cat === 'worker' || cat === 'analyzing'
    return (
      <svg className={cls} viewBox="0 0 24 24" width="24" height="24" aria-hidden="true">
        {/* 宝可梦水系泡泡与洛托姆星芒 */}
        <circle className="gv-float-1" cx="7.4" cy="4.2" r="1.35" fill="#1c8ef9" />
        <polygon className="gv-float-2" points="16.5,1.8 17.3,3.5 19,4.2 17.3,4.9 16.5,6.6 15.7,4.9 14,4.2 15.7,3.5" fill="#ffcb05" />
        {/* 精灵球徽章环 + 水系小鲸鱼 */}
        <g className="gv-bob">
          <circle cx="12" cy="14" r="7.6" fill="#ffffff" stroke="#102342" strokeWidth="1.6" />
          <path d="M 4.5 14 A 7.5 7.5 0 0 1 19.5 14 Z" fill="#ee4b59" stroke="#102342" strokeWidth="1.4" />
          <line x1="4.5" y1="14" x2="19.5" y2="14" stroke="#102342" strokeWidth="1.8" />
          <g className={isScan ? 'gv-eye-scan' : 'gv-blink-eye'}>
            <circle cx="12" cy="14" r="2.7" fill="#ffffff" stroke="#102342" strokeWidth="1.5" />
            <circle cx="12" cy="14" r="1.2" fill={isWork ? '#ffcb05' : '#1c8ef9'} />
          </g>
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
