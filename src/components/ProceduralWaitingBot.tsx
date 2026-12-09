import { useEffect, useId, useRef } from 'react'

export type ProceduralBotStyle = 'simple' | 'cute' | 'pixel'
export type ProceduralBotState = 'thinking' | 'searching' | 'working' | 'phone' | 'confirm'

class Spring {
  v: number
  target: number
  vel = 0
  private readonly k: number
  private readonly d: number

  constructor(initial: number, k = 160, d = 16) {
    this.v = initial
    this.target = initial
    this.k = k
    this.d = d
  }

  step(dt: number): number {
    this.vel += ((this.target - this.v) * this.k - this.vel * this.d) * dt
    this.v += this.vel * dt
    return this.v
  }
}

function mapCategoryToBotState(category: string, phrase: string): ProceduralBotState {
  const cat = category.trim().toLowerCase()
  if (cat === 'confirm' || phrase === '正在等你确认') return 'confirm'
  if (cat === 'phone' || phrase === '正在看屏幕') return 'phone'
  if (cat === 'code' || cat === 'file' || phrase === '正在写东西') return 'working'
  if (cat === 'web' || cat === 'memory' || phrase === '正在查资料' || phrase === '正在读网页') return 'searching'
  return 'thinking'
}

function isDarkTheme(): boolean {
  if (typeof document === 'undefined') return false
  return document.documentElement.dataset.theme === 'dark'
}

interface FrameState {
  t: number
  yaw: number
  pitch: number
  eyeX: number
  eyeY: number
  blink: number
  squash: number
  tilt: number
  pulseT: number
  dark: boolean
}

function drawSimple(state: ProceduralBotState, f: FrameState, uid: string): string {
  const shell1 = f.dark ? '#f1f3f7' : '#252830'
  const shell2 = f.dark ? '#cfd5e0' : '#13151a'
  const visor = '#0b0d12'
  const led = state === 'confirm' ? '#34d399' : '#f05a2b'

  const sy = f.squash + Math.sin(f.t * 2.6) * 0.022
  const sx = 1 / sy
  const bob = Math.sin(f.t * 2.6 - 0.5) * 2.2
  const cx = 55 + f.yaw * 3.5
  const cy = 50 + f.pitch * 2.5

  const proj = (base: number) => {
    const a = base + f.eyeX * 0.48
    return {
      x: cx + Math.sin(a) * 21,
      y: cy + 2 + f.eyeY * 7.5,
      rx: 4.3 * Math.max(0.45, Math.cos(a)),
      ry: Math.max(1.2, 6.8 * (1 - f.blink * 0.92)),
    }
  }
  const eL = proj(-0.36)
  const eR = proj(0.36)

  let visorContent = ''
  let topLight = ''
  if (state === 'thinking') {
    const d1 = 44 + Math.sin(f.t * 3.2) * 10
    const d2 = 55 + Math.sin(f.t * 3.2 - 1) * 10
    topLight = `<circle cx="${d1.toFixed(1)}" cy="${(cy - 21).toFixed(1)}" r="1.8" fill="${led}" opacity="0.9"/><circle cx="${d2.toFixed(1)}" cy="${(cy - 21).toFixed(1)}" r="1.4" fill="${led}" opacity="0.45"/>`
    visorContent =
      `<clipPath id="sl-${uid}"><rect x="${(eL.x - 9).toFixed(1)}" y="${(eL.y - 6).toFixed(1)}" width="18" height="16"/></clipPath>` +
      `<g clip-path="url(#sl-${uid})"><rect x="${(eL.x - eL.rx).toFixed(1)}" y="${(eL.y - eL.ry).toFixed(1)}" width="${(eL.rx * 2).toFixed(1)}" height="${(eL.ry * 2).toFixed(1)}" rx="${eL.rx.toFixed(1)}" fill="${led}"/></g>` +
      `<rect x="${(eR.x - eR.rx).toFixed(1)}" y="${(eR.y - eR.ry).toFixed(1)}" width="${(eR.rx * 2).toFixed(1)}" height="${(eR.ry * 2).toFixed(1)}" rx="${eR.rx.toFixed(1)}" fill="${led}"/>`
  } else if (state === 'searching') {
    const sxPos = cx + Math.sin(f.t * 3.8) * 18
    topLight = `<rect x="${(cx - 10).toFixed(1)}" y="${(cy - 22).toFixed(1)}" width="20" height="2" rx="1" fill="${led}" opacity="0.6"/>`
    visorContent =
      `<rect x="${(cx - 22).toFixed(1)}" y="${cy.toFixed(1)}" width="44" height="3.2" rx="1.6" fill="${led}" opacity="0.16"/>` +
      `<ellipse cx="${sxPos.toFixed(1)}" cy="${(cy + 1.6).toFixed(1)}" rx="10" ry="3.2" fill="${led}" opacity="0.35"/>` +
      `<rect x="${(sxPos - 5).toFixed(1)}" y="${(cy - 0.5).toFixed(1)}" width="10" height="4.2" rx="2.1" fill="${led}"/>` +
      `<circle cx="${sxPos.toFixed(1)}" cy="${(cy + 1.6).toFixed(1)}" r="1.4" fill="#fff"/>`
  } else if (state === 'working') {
    const w1 = 12 + ((f.t * 28) % 20)
    const w2 = 10 + (((f.t * 28) + 9) % 24)
    const w3 = 8 + (((f.t * 28) + 17) % 18)
    topLight = `<rect x="${(cx - 8).toFixed(1)}" y="${(cy - 22).toFixed(1)}" width="16" height="2.2" rx="1.1" fill="#38bdf8" opacity="${(0.5 + 0.5 * Math.sin(f.t * 8)).toFixed(2)}"/>`
    visorContent =
      `<rect x="${(cx - 18).toFixed(1)}" y="${(cy - 6).toFixed(1)}" width="${w1.toFixed(1)}" height="3" rx="1.5" fill="${led}"/>` +
      `<rect x="${(cx - 18).toFixed(1)}" y="${(cy + 0.5).toFixed(1)}" width="${w2.toFixed(1)}" height="3" rx="1.5" fill="#38bdf8"/>` +
      `<rect x="${(cx - 18).toFixed(1)}" y="${(cy + 7).toFixed(1)}" width="${w3.toFixed(1)}" height="3" rx="1.5" fill="#4ade80"/>`
  } else if (state === 'phone') {
    const tx = cx + Math.sin(f.t * 2.4) * 12
    const ty = cy + 1 + Math.cos(f.t * 3.1) * 5
    const rr = 3 + f.pulseT * 11
    visorContent =
      `<line x1="${(tx - 7).toFixed(1)}" y1="${ty.toFixed(1)}" x2="${(tx + 7).toFixed(1)}" y2="${ty.toFixed(1)}" stroke="${led}" stroke-width="1.6" opacity="0.5"/>` +
      `<line x1="${tx.toFixed(1)}" y1="${(ty - 7).toFixed(1)}" x2="${tx.toFixed(1)}" y2="${(ty + 7).toFixed(1)}" stroke="${led}" stroke-width="1.6" opacity="0.5"/>` +
      `<circle cx="${tx.toFixed(1)}" cy="${ty.toFixed(1)}" r="3.2" fill="${led}"/>` +
      (f.pulseT > 0
        ? `<circle cx="${tx.toFixed(1)}" cy="${ty.toFixed(1)}" r="${rr.toFixed(1)}" stroke="${led}" stroke-width="1.6" opacity="${(1 - f.pulseT).toFixed(2)}" fill="none"/>`
        : '')
  } else {
    topLight = `<rect x="${(cx - 11).toFixed(1)}" y="${(cy - 22).toFixed(1)}" width="22" height="2.5" rx="1.2" fill="${led}" opacity="0.9"/>`
    visorContent =
      `<path d="M ${(cx - 15).toFixed(1)} ${(cy + 4).toFixed(1)} Q ${(cx - 9.5).toFixed(1)} ${(cy - 4).toFixed(1)} ${(cx - 4).toFixed(1)} ${(cy + 4).toFixed(1)}" stroke="${led}" stroke-width="3.2" stroke-linecap="round" fill="none"/>` +
      `<path d="M ${(cx + 4).toFixed(1)} ${(cy + 4).toFixed(1)} Q ${(cx + 9.5).toFixed(1)} ${(cy - 4).toFixed(1)} ${(cx + 15).toFixed(1)} ${(cy + 4).toFixed(1)}" stroke="${led}" stroke-width="3.2" stroke-linecap="round" fill="none"/>`
  }

  return (
    `<defs><linearGradient id="sb-${uid}" x1="20" y1="18" x2="90" y2="82" gradientUnits="userSpaceOnUse"><stop offset="0%" stop-color="${shell1}"/><stop offset="100%" stop-color="${shell2}"/></linearGradient></defs>` +
    `<ellipse cx="55" cy="87" rx="${(24 * sx).toFixed(1)}" ry="3.8" fill="#000" opacity="${f.dark ? 0.45 : 0.14}"/>` +
    `<g transform="translate(0 ${bob.toFixed(2)}) translate(55 50) rotate(${f.tilt.toFixed(1)}) scale(${sx.toFixed(3)} ${sy.toFixed(3)}) translate(-55 -50)">` +
    `<rect x="${(cx - 34).toFixed(1)}" y="${(cy - 27).toFixed(1)}" width="68" height="54" rx="23" fill="url(#sb-${uid})"/>` +
    `<rect x="${(cx - 33).toFixed(1)}" y="${(cy - 26).toFixed(1)}" width="66" height="52" rx="22" fill="none" stroke="rgba(255,255,255,0.22)" stroke-width="1.2"/>` +
    topLight +
    `<rect x="${(cx - 27).toFixed(1)}" y="${(cy - 15).toFixed(1)}" width="54" height="33" rx="14" fill="${visor}"/>` +
    `<path d="M ${(cx - 20).toFixed(1)} ${(cy - 11.5).toFixed(1)} Q ${cx.toFixed(1)} ${(cy - 14.5).toFixed(1)} ${(cx + 20).toFixed(1)} ${(cy - 11.5).toFixed(1)}" stroke="#fff" stroke-width="1.3" opacity="0.2" fill="none" stroke-linecap="round"/>` +
    visorContent +
    '</g>'
  )
}

function drawCute(state: ProceduralBotState, f: FrameState, uid: string): string {
  const b1 = f.dark ? '#58b4ff' : '#4fa6ff'
  const b2 = f.dark ? '#2563eb' : '#2b7bf4'
  const belly = f.dark ? '#d8eeff' : '#f0f8ff'
  const pink = '#ff85b3'
  const sy = f.squash + Math.sin(f.t * 2.6) * 0.028
  const sx = 1 / sy
  const boopX = state === 'phone' ? Math.max(0, Math.sin(f.t * 5.2)) * 8 : 0
  const cx = 48 + boopX + f.yaw * 2
  const cy = 58 + Math.sin(f.t * 2.6) * 2.5
  const tailSpeed = state === 'working' ? 10 : 3.8
  const tailWag = (Math.sin(f.t * tailSpeed) * (state === 'working' ? 18 : 11)).toFixed(1)
  const eyeRy = Math.max(0.7, 3.2 * (1 - f.blink * 0.92))

  let oceanFx = ''
  if (state === 'thinking') {
    const b1y = cy - 26 - ((f.t * 14) % 18)
    const b2y = cy - 26 - (((f.t * 14) + 9) % 22)
    oceanFx =
      `<circle cx="${(cx + 4).toFixed(1)}" cy="${b1y.toFixed(1)}" r="2.8" fill="none" stroke="#7ce0ff" stroke-width="1.8" opacity="0.9"/>` +
      `<circle cx="${(cx + 11).toFixed(1)}" cy="${b2y.toFixed(1)}" r="4.5" fill="rgba(124,224,255,0.22)" stroke="#7ce0ff" stroke-width="1.8" opacity="0.85"/>`
  } else if (state === 'searching') {
    const s1 = (f.t * 0.9) % 1
    const s2 = ((f.t * 0.9) + 0.5) % 1
    oceanFx =
      `<path d="M ${(cx + 28 + s1 * 18).toFixed(1)} ${(cy - 10 - s1 * 6).toFixed(1)} A ${(12 + s1 * 10).toFixed(1)} ${(12 + s1 * 10).toFixed(1)} 0 0 1 ${(cx + 28 + s1 * 18).toFixed(1)} ${(cy + 10 + s1 * 6).toFixed(1)}" stroke="#7ce0ff" stroke-width="2.2" opacity="${(1 - s1).toFixed(2)}" fill="none" stroke-linecap="round"/>` +
      `<path d="M ${(cx + 28 + s2 * 18).toFixed(1)} ${(cy - 10 - s2 * 6).toFixed(1)} A ${(12 + s2 * 10).toFixed(1)} ${(12 + s2 * 10).toFixed(1)} 0 0 1 ${(cx + 28 + s2 * 18).toFixed(1)} ${(cy + 10 + s2 * 6).toFixed(1)}" stroke="#7ce0ff" stroke-width="2" opacity="${(1 - s2).toFixed(2)}" fill="none" stroke-linecap="round"/>` +
      `<circle cx="97" cy="${(cy - 4).toFixed(1)}" r="3.5" fill="#fbbf24" opacity="${(0.4 + 0.6 * Math.sin(f.t * 5)).toFixed(2)}"/>`
  } else if (state === 'working') {
    const p1 = (f.t * 1.8) % 1
    const p2 = ((f.t * 1.8) + 0.35) % 1
    const p3 = ((f.t * 1.8) + 0.7) % 1
    oceanFx =
      `<circle cx="${(cx + 2 - p1 * 12).toFixed(1)}" cy="${(cy - 22 - Math.sin(p1 * Math.PI) * 18).toFixed(1)}" r="2.8" fill="#7ce0ff" opacity="${(1 - p1).toFixed(2)}"/>` +
      `<circle cx="${(cx + 6 + p2 * 14).toFixed(1)}" cy="${(cy - 22 - Math.sin(p2 * Math.PI) * 20).toFixed(1)}" r="3.0" fill="${pink}" opacity="${(1 - p2).toFixed(2)}"/>` +
      `<circle cx="${(cx + 4 + p3 * 4).toFixed(1)}" cy="${(cy - 22 - Math.sin(p3 * Math.PI) * 22).toFixed(1)}" r="2.5" fill="#4ade80" opacity="${(1 - p3).toFixed(2)}"/>`
  } else if (state === 'phone') {
    const r = 3 + f.pulseT * 14
    oceanFx = f.pulseT > 0
      ? `<ellipse cx="${(cx + 34).toFixed(1)}" cy="${(cy + 2).toFixed(1)}" rx="${(r * 0.45).toFixed(1)}" ry="${r.toFixed(1)}" stroke="${pink}" stroke-width="2.2" opacity="${(1 - f.pulseT).toFixed(2)}" fill="none"/>`
      : ''
  } else {
    const hy = cy - 33 + Math.sin(f.t * 4) * 2.5
    oceanFx = `<path d="M ${(cx + 5).toFixed(1)} ${(hy + 7).toFixed(1)} C ${(cx - 3).toFixed(1)} ${(hy + 2).toFixed(1)}, ${(cx - 3).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 2).toFixed(1)} ${(hy - 5).toFixed(1)} C ${(cx + 4).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 5).toFixed(1)} ${(hy - 3).toFixed(1)}, ${(cx + 5).toFixed(1)} ${(hy - 3).toFixed(1)} C ${(cx + 5).toFixed(1)} ${(hy - 3).toFixed(1)}, ${(cx + 6).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 8).toFixed(1)} ${(hy - 5).toFixed(1)} C ${(cx + 13).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 13).toFixed(1)} ${(hy + 2).toFixed(1)}, ${(cx + 5).toFixed(1)} ${(hy + 7).toFixed(1)} Z" fill="${pink}"/>`
  }

  const whaleEye = state === 'confirm'
    ? `<path d="M ${(cx + 11).toFixed(1)} ${(cy + 1).toFixed(1)} Q ${(cx + 15).toFixed(1)} ${(cy - 4).toFixed(1)} ${(cx + 19).toFixed(1)} ${(cy + 1).toFixed(1)}" stroke="#0f223d" stroke-width="2.2" stroke-linecap="round" fill="none"/>`
    : `<ellipse cx="${(cx + 15 + f.eyeX * 2.5).toFixed(1)}" cy="${(cy + f.eyeY * 2.5).toFixed(1)}" rx="3.2" ry="${eyeRy.toFixed(1)}" fill="#0f223d"/>` +
      (eyeRy > 1.8 ? `<circle cx="${(cx + 16 + f.eyeX * 2.5).toFixed(1)}" cy="${(cy - 1.2 + f.eyeY * 2.5).toFixed(1)}" r="1.1" fill="#fff"/>` : '')

  return (
    `<defs><linearGradient id="wb-${uid}" x1="20" y1="30" x2="78" y2="78" gradientUnits="userSpaceOnUse"><stop offset="0%" stop-color="${b1}"/><stop offset="100%" stop-color="${b2}"/></linearGradient></defs>` +
    `<path d="M 14 84 Q 34 80 54 84 T 94 84" stroke="${f.dark ? '#1e3a5f' : '#93c5fd'}" stroke-width="2.2" fill="none" stroke-linecap="round" opacity="0.65"/>` +
    oceanFx +
    `<g transform="translate(${cx.toFixed(1)} ${cy.toFixed(1)}) rotate(${(f.tilt * 0.5).toFixed(1)}) scale(${sx.toFixed(3)} ${sy.toFixed(3)}) translate(${(-cx).toFixed(1)} ${(-cy).toFixed(1)})">` +
    `<g transform="rotate(${tailWag} ${(cx - 24).toFixed(1)} ${(cy + 2).toFixed(1)})">` +
    `<path d="M ${(cx - 22).toFixed(1)} ${(cy + 2).toFixed(1)} C ${(cx - 33).toFixed(1)} ${(cy - 7).toFixed(1)}, ${(cx - 40).toFixed(1)} ${(cy - 4).toFixed(1)}, ${(cx - 36).toFixed(1)} ${(cy + 4).toFixed(1)} C ${(cx - 33).toFixed(1)} ${(cy + 7).toFixed(1)}, ${(cx - 38).toFixed(1)} ${(cy + 13).toFixed(1)}, ${(cx - 32).toFixed(1)} ${(cy + 15).toFixed(1)} C ${(cx - 26).toFixed(1)} ${(cy + 16).toFixed(1)}, ${(cx - 23).toFixed(1)} ${(cy + 9).toFixed(1)}, ${(cx - 21).toFixed(1)} ${(cy + 6).toFixed(1)} Z" fill="url(#wb-${uid})"/>` +
    '</g>' +
    `<path d="M ${(cx - 25).toFixed(1)} ${(cy + 3).toFixed(1)} C ${(cx - 24).toFixed(1)} ${(cy - 16).toFixed(1)}, ${(cx - 5).toFixed(1)} ${(cy - 24).toFixed(1)}, ${(cx + 12).toFixed(1)} ${(cy - 20).toFixed(1)} C ${(cx + 26).toFixed(1)} ${(cy - 17).toFixed(1)}, ${(cx + 30).toFixed(1)} ${(cy - 5).toFixed(1)}, ${(cx + 28).toFixed(1)} ${(cy + 7).toFixed(1)} C ${(cx + 26).toFixed(1)} ${(cy + 18).toFixed(1)}, ${(cx + 13).toFixed(1)} ${(cy + 21).toFixed(1)}, ${(cx - 2).toFixed(1)} ${(cy + 20).toFixed(1)} C ${(cx - 16).toFixed(1)} ${(cy + 19).toFixed(1)}, ${(cx - 25).toFixed(1)} ${(cy + 12).toFixed(1)}, ${(cx - 25).toFixed(1)} ${(cy + 3).toFixed(1)} Z" fill="url(#wb-${uid})"/>` +
    `<path d="M ${(cx - 10).toFixed(1)} ${(cy + 16).toFixed(1)} Q ${(cx + 8).toFixed(1)} ${(cy + 11).toFixed(1)} ${(cx + 26).toFixed(1)} ${(cy + 10).toFixed(1)} C ${(cx + 22).toFixed(1)} ${(cy + 18).toFixed(1)}, ${(cx + 10).toFixed(1)} ${(cy + 21).toFixed(1)}, ${(cx - 2).toFixed(1)} ${(cy + 20).toFixed(1)} C ${(cx - 6).toFixed(1)} ${(cy + 20).toFixed(1)}, ${(cx - 9).toFixed(1)} ${(cy + 18).toFixed(1)}, ${(cx - 10).toFixed(1)} ${(cy + 16).toFixed(1)} Z" fill="${belly}" opacity="0.94"/>` +
    `<ellipse cx="${(cx + 5).toFixed(1)}" cy="${(cy - 12).toFixed(1)}" rx="8" ry="2.4" transform="rotate(14 ${(cx + 5).toFixed(1)} ${(cy - 12).toFixed(1)})" fill="#fff" opacity="0.35"/>` +
    `<ellipse cx="${(cx + 11).toFixed(1)}" cy="${(cy + 6.5).toFixed(1)}" rx="3.4" ry="1.8" fill="${pink}" opacity="0.72"/>` +
    `<path d="M ${(cx + 18).toFixed(1)} ${(cy + 7.5).toFixed(1)} Q ${(cx + 22).toFixed(1)} ${(cy + 10).toFixed(1)} ${(cx + 25).toFixed(1)} ${(cy + 7).toFixed(1)}" stroke="#0f223d" stroke-width="1.6" stroke-linecap="round" fill="none"/>` +
    whaleEye +
    '</g>'
  )
}

function drawPixel(state: ProceduralBotState, f: FrameState): string {
  const hood = f.dark ? '#1e355e' : '#183b5c'
  const stroke = f.dark ? '#f2c94c' : '#2e244e'
  const gold = '#f2c94c'
  const cyan = '#7ce0ff'
  const hop = Math.floor(f.t * (state === 'working' ? 5 : 2.5)) % 2 === 0 ? 0 : -3
  const cx = 52
  const cy = 56 + hop
  const gx = Math.round(f.eyeX * 3) * 1.5

  let pxFx = ''
  let pxEyes = `<rect x="${(cx - 12 + gx).toFixed(1)}" y="${cy - 3}" width="6" height="7" fill="${cyan}"/><rect x="${(cx + 6 + gx).toFixed(1)}" y="${cy - 3}" width="6" height="7" fill="${cyan}"/>`
  if (state === 'thinking') {
    const qy = 14 + (Math.floor(f.t * 2.5) % 2) * -3
    pxFx = `<rect x="78" y="${qy}" width="20" height="18" fill="${f.dark ? '#15102c' : '#fff'}" stroke="${gold}" stroke-width="2"/><text x="84" y="${qy + 14}" font-size="13" font-weight="900" fill="${gold}">?</text>`
  } else if (state === 'searching') {
    const sx = cx - 14 + ((Math.floor(f.t * 8) % 6) * 4.5)
    pxEyes = `<rect x="${cx - 16}" y="${cy}" width="32" height="3" fill="${gold}" opacity="0.25"/><rect x="${sx.toFixed(1)}" y="${cy - 1}" width="8" height="5" fill="${gold}"/>`
    pxFx = `<rect x="86" y="34" width="4" height="4" fill="${cyan}" opacity="${Math.floor(f.t * 4) % 2}"/><rect x="92" y="50" width="4" height="4" fill="${gold}" opacity="${(Math.floor(f.t * 4) + 1) % 2}"/>`
  } else if (state === 'working') {
    const y1 = 42 - ((Math.floor(f.t * 6) % 4) * 6)
    const y2 = 46 - (((Math.floor(f.t * 6) + 2) % 4) * 6)
    pxFx = `<rect x="82" y="${y1}" width="6" height="6" fill="${cyan}"/><rect x="92" y="${y2}" width="6" height="6" fill="${gold}"/><rect x="86" y="${y2 - 8}" width="4" height="4" fill="#4ade80"/>`
  } else if (state === 'phone') {
    const cy2 = 38 + (Math.floor(f.t * 3) % 3) * 8
    pxFx = `<path d="M84 ${cy2} L84 ${cy2 + 12} L88 ${cy2 + 9} L93 ${cy2 + 9} Z" fill="${gold}" stroke="#0b081a" stroke-width="1.5"/>`
  } else {
    const ey = 14 + (Math.floor(f.t * 3) % 2) * -3
    pxEyes = `<path d="M${cx - 14} ${cy + 2} h3 v-3 h4 v3 h3" stroke="${gold}" stroke-width="2.5" fill="none"/><path d="M${cx + 4} ${cy + 2} h3 v-3 h4 v3 h3" stroke="${gold}" stroke-width="2.5" fill="none"/>`
    pxFx = `<rect x="82" y="${ey}" width="16" height="18" fill="${gold}"/><rect x="88" y="${ey + 3}" width="4" height="7" fill="#0b081a"/><rect x="88" y="${ey + 12}" width="4" height="3" fill="#0b081a"/>`
  }

  return (
    `<rect x="30" y="84" width="44" height="4" fill="#000" opacity="0.28"/>` +
    pxFx +
    '<g style="image-rendering:pixelated">' +
    `<rect x="${cx - 2}" y="${cy - 34}" width="6" height="4" fill="${cyan}"/>` +
    `<rect x="${cx - 5}" y="${cy - 30}" width="4" height="5" fill="${cyan}"/>` +
    `<rect x="${cx - 32}" y="${cy - 2}" width="8" height="7" fill="${hood}" stroke="${stroke}" stroke-width="2"/>` +
    `<rect x="${cx + 24}" y="${cy - 2}" width="8" height="7" fill="${hood}" stroke="${stroke}" stroke-width="2"/>` +
    `<rect x="${cx - 24}" y="${cy - 25}" width="48" height="46" fill="${hood}" stroke="${stroke}" stroke-width="2.5"/>` +
    `<rect x="${cx - 13}" y="${cy - 21}" width="3.5" height="3.5" fill="#fff"/>` +
    `<rect x="${cx + 9.5}" y="${cy - 21}" width="3.5" height="3.5" fill="#fff"/>` +
    `<rect x="${cx - 18}" y="${cy - 11}" width="36" height="25" fill="#0b081a"/>` +
    pxEyes +
    '</g>'
  )
}

export function ProceduralWaitingBot({
  style,
  category,
  phrase,
  reduced = false,
}: {
  style: ProceduralBotStyle
  category: string
  phrase: string
  reduced?: boolean
}) {
  const state = mapCategoryToBotState(category, phrase)
  const svgRef = useRef<SVGSVGElement | null>(null)
  const rawId = useId()
  const uid = rawId.replace(/[^a-zA-Z0-9_-]/g, '')

  useEffect(() => {
    const svg = svgRef.current
    if (!svg) return

    const render = (f: FrameState) => {
      svg.innerHTML =
        style === 'simple'
          ? drawSimple(state, f, uid)
          : style === 'cute'
            ? drawCute(state, f, uid)
            : drawPixel(state, f)
    }

    if (reduced) {
      render({ t: 0, yaw: 0, pitch: 0, eyeX: 0, eyeY: 0, blink: 0, squash: 1, tilt: 0, pulseT: 0.35, dark: isDarkTheme() })
      return
    }

    const yaw = new Spring(0, 130, 14)
    const pitch = new Spring(0, 130, 14)
    const eyeX = new Spring(0, 260, 20)
    const eyeY = new Spring(0, 260, 20)
    const blink = new Spring(0, 520, 26)
    const squash = new Spring(1, 210, 15)
    const tilt = new Spring(0, 120, 13)

    let t = 0
    let nextCue = 0.12
    let nextBlink = 1.8
    let pulseT = 0
    let lastTs = performance.now()
    let rafId = 0
    let blinkTimer: number | null = null

    const updateCue = () => {
      if (state === 'thinking') {
        const a = Math.random() > 0.5 ? 0.45 : -0.35
        yaw.target = a
        pitch.target = -0.38
        eyeX.target = a * 1.2
        eyeY.target = -0.45
        tilt.target = a * 9
        nextCue = t + 1.4 + Math.random() * 0.9
      } else if (state === 'searching') {
        const dir = yaw.target > 0 ? -0.68 : 0.68
        yaw.target = dir
        pitch.target = 0
        eyeX.target = dir * 1.15
        eyeY.target = 0
        tilt.target = dir * 5
        nextCue = t + 0.95
      } else if (state === 'working') {
        yaw.target = (Math.random() - 0.5) * 0.4
        pitch.target = 0.18
        eyeX.target = (Math.random() - 0.5) * 0.8
        eyeY.target = 0.22
        tilt.target = (Math.random() - 0.5) * 5
        squash.vel -= 0.45
        nextCue = t + 0.36
      } else if (state === 'phone') {
        yaw.target = 0.4
        pitch.target = (Math.random() - 0.5) * 0.45
        eyeX.target = 0.65
        eyeY.target = pitch.target
        tilt.target = 3.5
        squash.vel += 0.65
        pulseT = 0.01
        nextCue = t + 0.95
      } else {
        yaw.target = 0
        pitch.target = -0.05
        eyeX.target = 0
        eyeY.target = -0.05
        tilt.target = Math.sin(t * 2.5) * 5
        squash.vel += 0.5
        nextCue = t + 1.0
      }
    }

    let disposed = false
    let syncRaf = false
    let callingRaf = false

    const scheduleNext = () => {
      if (disposed || syncRaf) return
      callingRaf = true
      rafId = window.requestAnimationFrame(now => {
        if (callingRaf) {
          syncRaf = true
        }
        if (disposed) return
        tick(now)
      })
      callingRaf = false
    }

    const tick = (now: number) => {
      if (disposed) return
      const dt = Math.min(0.05, Math.max(0.001, (now - lastTs) / 1000))
      lastTs = now
      t += dt
      if (t >= nextCue) updateCue()
      if (t >= nextBlink) {
        blink.target = 1
        blinkTimer = window.setTimeout(() => { blink.target = 0 }, 110)
        nextBlink = t + 2.3 + Math.random() * 2.5
      }
      if (pulseT > 0) {
        pulseT += dt * 1.2
        if (pulseT >= 1) pulseT = 0
      }
      yaw.step(dt)
      pitch.step(dt)
      eyeX.step(dt)
      eyeY.step(dt)
      blink.step(dt)
      squash.step(dt)
      tilt.step(dt)

      render({
        t,
        yaw: yaw.v,
        pitch: pitch.v,
        eyeX: eyeX.v,
        eyeY: eyeY.v,
        blink: blink.v,
        squash: squash.v,
        tilt: tilt.v,
        pulseT,
        dark: isDarkTheme(),
      })
      scheduleNext()
    }

    scheduleNext()
    return () => {
      disposed = true
      window.cancelAnimationFrame(rafId)
      if (blinkTimer !== null) window.clearTimeout(blinkTimer)
    }
  }, [style, state, reduced, uid])

  return (
    <svg
      ref={svgRef}
      className="whale-procedural-bot"
      width="36"
      height="32"
      viewBox="0 0 110 100"
      fill="none"
      aria-hidden="true"
    />
  )
}
