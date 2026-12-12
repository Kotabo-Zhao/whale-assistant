import { signals, type WorkPhrase } from '../chat/workingStatus'

const art = {
  upload: <><path d="M5 20v6h28v-6"/><path d="M19 19V6m-7 7 7-7 7 7"/></>,
  dictate: <><path d="M6 12v3a8 8 0 0 0 16 0v-3M14 23v5M9 28h10"/><rect x="11" y="4" width="6" height="14" rx="3"/><path d="M27 10h6m-6 6h8m-8 6h4"/></>,
  document: <><path d="M9 3h13l7 7v19H9zM22 3v7h7"/><path d="M14 15h10m-10 5h10m-10 5h6"/></>,
  think: <>{[5, 12, 19, 26, 33].map((x, i) =>
    <path key={x} d={`M${x} ${9+Math.abs(2-i)*2}v${14-Math.abs(2-i)*4}`} style={{ animationDelay: `${i * 100}ms` }} />)}</>,
  search: <><path opacity=".4" d="M4 9h14M4 16h10M4 23h18"/><g><circle cx="23" cy="14" r="7"/><path d="m28 19 6 6"/></g></>,
  read: <><path opacity=".55" d="M6 5h26v22H6zM6 11h26"/><g><path d="M11 16h15M11 21h10"/></g></>,
  sort: <>{[8,16,24].map((y,i) => <path key={y} d={`M6 ${y}h${26-i*6}`} style={{animationDelay:`${i*140}ms`}}/>)}</>,
  confirm: <><circle cx="19" cy="16" r="11"/><path d="M19 10v7m0 5v.1"/></>,
  adjust: <><path opacity=".5" d="M5 10h28M5 22h28"/><g><circle cx="12" cy="10" r="3"/></g><g><circle cx="26" cy="22" r="3"/></g></>,
  stop: <><circle opacity=".4" cx="19" cy="16" r="12"/><rect x="13" y="10" width="12" height="12" rx="2" fill="currentColor"/></>,
  write: <><path opacity=".5" d="M4 25h29"/><g><path d="m10 21 2-6 11-11 4 4-11 11zM20 7l4 4"/></g></>,
  scan: <><path d="M6 12V6h7m12 0h7v6m0 8v6h-7m-12 0H6v-6"/><path d="M9 16h20"/></>,
  route: <><path opacity=".5" d="M5 16h10l6-9h11M15 16l6 9h11"/><circle cx="5" cy="16" r="2"/><circle cx="32" cy="7" r="3"/><circle cx="32" cy="25" r="3"/></>,
}

export function WorkSignal({ phrase }: { phrase: WorkPhrase }) {
  const mode = signals[phrase]
  return <svg key={mode} className="work-signal" viewBox="0 0 38 32" fill="none"
    stroke="currentColor" strokeWidth={mode === 'think' ? 3.5 : 2.4}
    strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{art[mode]}</svg>
}
