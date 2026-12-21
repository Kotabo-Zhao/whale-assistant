import type { InterfaceStyle } from '../theme'

// Decorative layers share the existing avatar's centre and never intercept touches.
export function ThemeEmblem({ style }: { style: InterfaceStyle }) {
  if (style === 'pixel') return null
  return (
    <svg className="theme-emblem" viewBox="0 0 340 144" aria-hidden="true" focusable="false">
      {style === 'cute' && <>
        <circle cx="170" cy="72" r="65" fill="#50cdf3" fillOpacity=".15" stroke="#60beef" strokeDasharray="3 5" />
        <path fill="#45bcf9" opacity=".26" d="M5 88Q29 112 60 80T135 81T212 79T285 83Q312 100 335 70Q304 128 230 117T103 120Q34 125 5 88"/>
        <path d="M15 95Q39 111 74 88T145 91T224 92T299 86L326 79Q274 134 183 114T84 113Q43 122 15 95" fill="#1398f4" opacity=".48"/>
        <path d="M32 107Q60 115 85 101T128 99M210 109Q236 117 268 107" stroke="white" strokeLinecap="round" strokeWidth="3" fill="none"/>
        {[[54,59,8],[83,79,5],[99,42,11],[250,79,7],[283,44,10],[310,62,4]].map(([x,y,r],i) =>
          <g key={x} className="tide-bubble" style={{animationDelay: `-${i * .61}s`}}>
            <circle cx={x} cy={y} r={r} fill="#8be5ff" fillOpacity=".5" stroke="#309ae6" strokeWidth="1.5"/>
            <circle cx={x-r*.32} cy={y-r*.35} r={r*.24} fill="white"/>
          </g>)}
        <path fill="#ffd53b" stroke="#aa6719" d="M74 23l3 8 8 3-8 3-3 8-3-8-8-3 8-3zm169 17 4 10 10 4-10 4-4 10-4-10-10-4 10-4z"/>
      </>}
      {style === 'simple' && <>
        <g stroke="currentColor" opacity=".24">
          {Array.from({ length: 61 }, (_,i) => <path key={i} d={`M${20+i*5} 109v${i%5 ? 3 : 7}`}/>)}
          <circle cx="170" cy="69" r="48" fill="none" strokeDasharray="1 4"/>
        </g>
        <path stroke="currentColor" opacity=".2" d="M10 69H330"/>
        <g stroke="var(--blue)" strokeWidth="2" strokeLinecap="round">
          {Array.from({ length: 26 }, (_, i) => {
            const amplitude = 1 + 17 * Math.sin(i * .35) ** 2 * Math.sin(i * Math.PI / 25) ** 2
            const x = 14 + 4 * i
            return <path key={i} className="scope-trace" style={{animationDelay: `${i * 16}ms`}}
              d={`M${x} ${69-amplitude}v${2*amplitude} M${340-x} ${69-amplitude}v${2*amplitude}`}/>
          })}
        </g>
        <path d="M167 110h6l-3 5z" fill="var(--blue)"/>
      </>}
      {style === 'phantom' && <>
        <g className="heist-burst" strokeLinejoin="miter">
          <path fill="#09090d" stroke="white" strokeWidth="3" d="M12 106l77-33L46 34l84 23-18-46 62 29 55-32-13 38 109-24-78 46 52 14-79 10 22 39-67-22-78 26 20-40z"/>
          <path fill="#ed0027" d="M6 118l133-64-45-32 82 32 84-40-32 35 108-9-142 50 25 39-59-34-90 34 36-36z"/>
          <path fill="#ffdc18" stroke="#111" strokeWidth="3" d="M69 28l8 12 16-3-10 13 7 15-15-6-12 10 2-16-13-9 16-2zm199 45 6 12 14 1-10 9 3 13-12-7-12 7 3-13-10-9 14-1z"/>
          <path stroke="#fff" strokeWidth="3" d="M91 84l38-16m85-4 44-13M114 97l22-9"/>
        </g>
      </>}
    </svg>
  )
}
