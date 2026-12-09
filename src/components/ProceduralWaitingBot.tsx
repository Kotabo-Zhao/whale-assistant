import { useEffect, useId, useRef } from 'react'

export type ProceduralBotStyle = 'simple' | 'cute' | 'phantom' | 'pixel'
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
  // Pokémon Rotom Phone × Water-Type Whale Partner Procedural Sprite
  const ink = '#102342'
  const b1 = f.dark ? '#56c2ff' : '#3eb3ff'
  const b2 = f.dark ? '#1875e6' : '#167ae8'
  const belly = f.dark ? '#e4f3ff' : '#f4faff'
  const rotomRed = f.dark ? '#ff5765' : '#ee4b59'
  const starGold = '#ffcb05'
  const hpGreen = '#22c58b'
  const cheek = '#ff7fa8'

  const sy = f.squash + Math.sin(f.t * 2.8) * 0.028
  const sx = 1 / sy
  const boopX = state === 'phone' ? Math.max(0, Math.sin(f.t * 5.2)) * 7 : 0
  const cx = (state === 'phone' ? 40 : 48) + boopX + f.yaw * 2
  const cy = (state === 'working' ? 54 : 58) + Math.sin(f.t * 2.8) * 2.4
  const tailSpeed = state === 'working' ? 10.5 : 4.0
  const tailWag = (Math.sin(f.t * tailSpeed) * (state === 'working' ? 18 : 11)).toFixed(1)
  const eyeRy = Math.max(0.7, 3.2 * (1 - f.blink * 0.92))

  let pokeFx = ''
  if (state === 'thinking') {
    // Gently rocking mini Poké Ball floating above + rising Water-Type bubbles
    const rock = (Math.sin(f.t * 3.8) * 16).toFixed(1)
    const pbY = cy - 33 + Math.sin(f.t * 3.2) * 2
    const btnGlow = (0.45 + 0.55 * Math.sin(f.t * 6.5)).toFixed(2)
    const b1y = cy - 22 - ((f.t * 14) % 16)
    const b2y = cy - 24 - (((f.t * 14) + 8) % 18)
    pokeFx =
      `<circle cx="${(cx - 12).toFixed(1)}" cy="${b1y.toFixed(1)}" r="2.4" fill="rgba(56,182,255,0.22)" stroke="#56c2ff" stroke-width="1.5"/>` +
      `<circle cx="${(cx + 22).toFixed(1)}" cy="${b2y.toFixed(1)}" r="3.2" fill="rgba(56,182,255,0.2)" stroke="#56c2ff" stroke-width="1.5"/>` +
      `<g transform="translate(${(cx + 5).toFixed(1)} ${pbY.toFixed(1)}) rotate(${rock})">` +
      `<circle cx="0" cy="0" r="8.2" fill="#ffffff" stroke="${ink}" stroke-width="1.8"/>` +
      `<path d="M -8.1 0 A 8.1 8.1 0 0 1 8.1 0 Z" fill="${rotomRed}" stroke="${ink}" stroke-width="1.5"/>` +
      `<line x1="-8.1" y1="0" x2="8.1" y2="0" stroke="${ink}" stroke-width="2"/>` +
      `<circle cx="0" cy="0" r="2.8" fill="#ffffff" stroke="${ink}" stroke-width="1.5"/>` +
      `<circle cx="0" cy="0" r="1.3" fill="${rotomRed}" opacity="${btnGlow}"/>` +
      '</g>'
  } else if (state === 'searching') {
    // Rotom Pokédex cyan scanner cone + diamond lock-on reticle over golden target
    const sweepY = cy - 8 + Math.sin(f.t * 4.2) * 10
    const pulse = (0.55 + 0.45 * Math.sin(f.t * 6)).toFixed(2)
    pokeFx =
      `<polygon points="${(cx + 24).toFixed(1)},${(cy - 3).toFixed(1)} 95,${(sweepY - 14).toFixed(1)} 95,${(sweepY + 14).toFixed(1)}" fill="rgba(56,182,255,0.18)"/>` +
      `<line x1="${(cx + 24).toFixed(1)}" y1="${(cy - 3).toFixed(1)}" x2="92" y2="${sweepY.toFixed(1)}" stroke="#38b6ff" stroke-width="1.8" stroke-dasharray="4 3"/>` +
      `<g transform="translate(92 ${sweepY.toFixed(1)})">` +
      `<polygon points="0,-10 10,0 0,10 -10,0" fill="none" stroke="${rotomRed}" stroke-width="2"/>` +
      `<circle cx="0" cy="0" r="3.4" fill="${starGold}" stroke="${ink}" stroke-width="1.3" opacity="${pulse}"/>` +
      '</g>'
  } else if (state === 'working') {
    // Bubble Beam / Water Pulse + Star Gold level-up sparkles + Pokémon HP/EXP charge bar
    const p1 = (f.t * 1.9) % 1
    const p2 = ((f.t * 1.9) + 0.34) % 1
    const p3 = ((f.t * 1.9) + 0.68) % 1
    const expW = 10 + ((f.t * 36) % 44)
    pokeFx =
      `<circle cx="${(cx - 2 - p1 * 12).toFixed(1)}" cy="${(cy - 22 - Math.sin(p1 * Math.PI) * 17).toFixed(1)}" r="3.1" fill="#70d2ff" stroke="${ink}" stroke-width="1.2" opacity="${(1 - p1).toFixed(2)}"/>` +
      `<circle cx="${(cx + 8 + p2 * 15).toFixed(1)}" cy="${(cy - 22 - Math.sin(p2 * Math.PI) * 19).toFixed(1)}" r="3.5" fill="${starGold}" stroke="${ink}" stroke-width="1.2" opacity="${(1 - p2).toFixed(2)}"/>` +
      `<circle cx="${(cx + 4 + p3 * 5).toFixed(1)}" cy="${(cy - 22 - Math.sin(p3 * Math.PI) * 21).toFixed(1)}" r="2.7" fill="${rotomRed}" stroke="${ink}" stroke-width="1.1" opacity="${(1 - p3).toFixed(2)}"/>` +
      `<rect x="22" y="83" width="64" height="9" rx="4.5" fill="${f.dark ? '#0a1628' : '#ffffff'}" stroke="${ink}" stroke-width="1.8"/>` +
      `<rect x="24.5" y="85.2" width="${expW.toFixed(1)}" height="4.6" rx="2.3" fill="${expW > 42 ? starGold : hpGreen}"/>`
  } else if (state === 'phone') {
    // Miniature Rotom Phone (red casing + tiny blue electric ears + glowing screen + tap pulse)
    const rr = 3 + f.pulseT * 11
    pokeFx =
      `<g transform="translate(88 53) rotate(-6)">` +
      `<polygon points="-7,-17 -12,-23 -3,-17" fill="#38b6ff" stroke="${ink}" stroke-width="1.2"/>` +
      `<polygon points="7,-17 12,-23 3,-17" fill="#38b6ff" stroke="${ink}" stroke-width="1.2"/>` +
      `<rect x="-11" y="-17" width="22" height="34" rx="5.5" fill="${rotomRed}" stroke="${ink}" stroke-width="1.8"/>` +
      `<rect x="-8" y="-12.5" width="16" height="23" rx="3" fill="${f.dark ? '#11294d' : '#e6f5ff'}" stroke="${ink}" stroke-width="1.2"/>` +
      `<circle cx="0" cy="-1" r="4.2" fill="#38b6ff" opacity="0.85"/>` +
      `<line x1="-4.2" y1="-1" x2="4.2" y2="-1" stroke="#ffffff" stroke-width="1.2"/>` +
      `<circle cx="0" cy="-1" r="1.4" fill="#ffffff"/>` +
      `<circle cx="0" cy="13.5" r="1.5" fill="#ffffff"/>` +
      '</g>' +
      (f.pulseT > 0
        ? `<circle cx="77" cy="54" r="${rr.toFixed(1)}" stroke="${starGold}" stroke-width="2" opacity="${(1 - f.pulseT).toFixed(2)}" fill="none"/>`
        : '')
  } else {
    // Gotcha! Pokémon Friendship Heart + Golden Starburst
    const hy = cy - 34 + Math.sin(f.t * 4.5) * 2.5
    const sScale = (0.85 + 0.2 * Math.sin(f.t * 6)).toFixed(2)
    pokeFx =
      `<path d="M ${(cx + 5).toFixed(1)} ${(hy + 7).toFixed(1)} C ${(cx - 3).toFixed(1)} ${(hy + 2).toFixed(1)}, ${(cx - 3).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 2).toFixed(1)} ${(hy - 5).toFixed(1)} C ${(cx + 4).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 5).toFixed(1)} ${(hy - 3).toFixed(1)}, ${(cx + 5).toFixed(1)} ${(hy - 3).toFixed(1)} C ${(cx + 5).toFixed(1)} ${(hy - 3).toFixed(1)}, ${(cx + 6).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 8).toFixed(1)} ${(hy - 5).toFixed(1)} C ${(cx + 13).toFixed(1)} ${(hy - 5).toFixed(1)}, ${(cx + 13).toFixed(1)} ${(hy + 2).toFixed(1)}, ${(cx + 5).toFixed(1)} ${(hy + 7).toFixed(1)} Z" fill="${rotomRed}" stroke="${ink}" stroke-width="1.5"/>` +
      `<g transform="translate(${(cx + 22).toFixed(1)} ${(hy - 1).toFixed(1)}) scale(${sScale})">` +
      `<polygon points="0,-7 2,-2 7,0 2,2 0,7 -2,2 -7,0 -2,-2" fill="${starGold}" stroke="${ink}" stroke-width="1.2"/>` +
      '</g>' +
      `<g transform="translate(${(cx - 11).toFixed(1)} ${(hy + 2).toFixed(1)}) scale(${sScale})">` +
      `<polygon points="0,-5 1.5,-1.5 5,0 1.5,1.5 0,5 -1.5,1.5 -5,0 -1.5,-1.5" fill="${starGold}" stroke="${ink}" stroke-width="1.1"/>` +
      '</g>'
  }

  const whaleEye = state === 'confirm'
    ? `<path d="M ${(cx + 11).toFixed(1)} ${(cy + 1).toFixed(1)} Q ${(cx + 15).toFixed(1)} ${(cy - 4.2).toFixed(1)} ${(cx + 19).toFixed(1)} ${(cy + 1).toFixed(1)}" stroke="${ink}" stroke-width="2.3" stroke-linecap="round" fill="none"/>`
    : `<ellipse cx="${(cx + 15 + f.eyeX * 2.5).toFixed(1)}" cy="${(cy + f.eyeY * 2.5).toFixed(1)}" rx="3.2" ry="${eyeRy.toFixed(1)}" fill="${ink}"/>` +
      (eyeRy > 1.8 ? `<circle cx="${(cx + 16 + f.eyeX * 2.5).toFixed(1)}" cy="${(cy - 1.2 + f.eyeY * 2.5).toFixed(1)}" r="1.2" fill="#fff"/>` : '')

  return (
    `<defs><linearGradient id="wb-${uid}" x1="20" y1="30" x2="78" y2="78" gradientUnits="userSpaceOnUse"><stop offset="0%" stop-color="${b1}"/><stop offset="100%" stop-color="${b2}"/></linearGradient></defs>` +
    (state !== 'working'
      ? `<path d="M 14 84 Q 34 80 54 84 T 94 84" stroke="${f.dark ? '#2b558a' : '#7ec5ff'}" stroke-width="2.4" fill="none" stroke-linecap="round" opacity="0.72"/>`
      : '') +
    pokeFx +
    `<g transform="translate(${cx.toFixed(1)} ${cy.toFixed(1)}) rotate(${(f.tilt * 0.5).toFixed(1)}) scale(${sx.toFixed(3)} ${sy.toFixed(3)}) translate(${(-cx).toFixed(1)} ${(-cy).toFixed(1)})">` +
    `<g transform="rotate(${tailWag} ${(cx - 24).toFixed(1)} ${(cy + 2).toFixed(1)})">` +
    `<path d="M ${(cx - 22).toFixed(1)} ${(cy + 2).toFixed(1)} C ${(cx - 33).toFixed(1)} ${(cy - 7).toFixed(1)}, ${(cx - 40).toFixed(1)} ${(cy - 4).toFixed(1)}, ${(cx - 36).toFixed(1)} ${(cy + 4).toFixed(1)} C ${(cx - 33).toFixed(1)} ${(cy + 7).toFixed(1)}, ${(cx - 38).toFixed(1)} ${(cy + 13).toFixed(1)}, ${(cx - 32).toFixed(1)} ${(cy + 15).toFixed(1)} C ${(cx - 26).toFixed(1)} ${(cy + 16).toFixed(1)}, ${(cx - 23).toFixed(1)} ${(cy + 9).toFixed(1)}, ${(cx - 21).toFixed(1)} ${(cy + 6).toFixed(1)} Z" fill="url(#wb-${uid})" stroke="${ink}" stroke-width="2" stroke-linejoin="round"/>` +
    '</g>' +
    `<path d="M ${(cx - 25).toFixed(1)} ${(cy + 3).toFixed(1)} C ${(cx - 24).toFixed(1)} ${(cy - 16).toFixed(1)}, ${(cx - 5).toFixed(1)} ${(cy - 24).toFixed(1)}, ${(cx + 12).toFixed(1)} ${(cy - 20).toFixed(1)} C ${(cx + 26).toFixed(1)} ${(cy - 17).toFixed(1)}, ${(cx + 30).toFixed(1)} ${(cy - 5).toFixed(1)}, ${(cx + 28).toFixed(1)} ${(cy + 7).toFixed(1)} C ${(cx + 26).toFixed(1)} ${(cy + 18).toFixed(1)}, ${(cx + 13).toFixed(1)} ${(cy + 21).toFixed(1)}, ${(cx - 2).toFixed(1)} ${(cy + 20).toFixed(1)} C ${(cx - 16).toFixed(1)} ${(cy + 19).toFixed(1)}, ${(cx - 25).toFixed(1)} ${(cy + 12).toFixed(1)}, ${(cx - 25).toFixed(1)} ${(cy + 3).toFixed(1)} Z" fill="url(#wb-${uid})" stroke="${ink}" stroke-width="2.1" stroke-linejoin="round"/>` +
    `<path d="M ${(cx - 9).toFixed(1)} ${(cy + 15.5).toFixed(1)} Q ${(cx + 8).toFixed(1)} ${(cy + 11).toFixed(1)} ${(cx + 25.5).toFixed(1)} ${(cy + 10).toFixed(1)} C ${(cx + 21.5).toFixed(1)} ${(cy + 17.5).toFixed(1)}, ${(cx + 10).toFixed(1)} ${(cy + 20).toFixed(1)}, ${(cx - 2).toFixed(1)} ${(cy + 19).toFixed(1)} C ${(cx - 6).toFixed(1)} ${(cy + 19).toFixed(1)}, ${(cx - 8).toFixed(1)} ${(cy + 17.5).toFixed(1)}, ${(cx - 9).toFixed(1)} ${(cy + 15.5).toFixed(1)} Z" fill="${belly}" opacity="0.96"/>` +
    `<ellipse cx="${(cx + 4).toFixed(1)}" cy="${(cy - 12).toFixed(1)}" rx="7.8" ry="2.3" transform="rotate(14 ${(cx + 4).toFixed(1)} ${(cy - 12).toFixed(1)})" fill="#fff" opacity="0.45"/>` +
    // Tiny Water-Type Poké-emblem dot on side flank
    `<circle cx="${(cx - 7).toFixed(1)}" cy="${(cy + 4).toFixed(1)}" r="4.2" fill="#ffffff" stroke="${ink}" stroke-width="1.3"/>` +
    `<path d="M ${(cx - 11.2).toFixed(1)} ${(cy + 4).toFixed(1)} A 4.2 4.2 0 0 1 ${(cx - 2.8).toFixed(1)} ${(cy + 4).toFixed(1)} Z" fill="${rotomRed}"/>` +
    `<line x1="${(cx - 11.2).toFixed(1)}" y1="${(cy + 4).toFixed(1)}" x2="${(cx - 2.8).toFixed(1)}" y2="${(cy + 4).toFixed(1)}" stroke="${ink}" stroke-width="1.2"/>` +
    `<circle cx="${(cx - 7).toFixed(1)}" cy="${(cy + 4).toFixed(1)}" r="1.4" fill="#ffffff" stroke="${ink}" stroke-width="1"/>` +
    `<ellipse cx="${(cx + 11).toFixed(1)}" cy="${(cy + 6.5).toFixed(1)}" rx="3.4" ry="1.8" fill="${cheek}" opacity="0.78"/>` +
    `<path d="M ${(cx + 18).toFixed(1)} ${(cy + 7.5).toFixed(1)} Q ${(cx + 22).toFixed(1)} ${(cy + 10).toFixed(1)} ${(cx + 25).toFixed(1)} ${(cy + 7).toFixed(1)}" stroke="${ink}" stroke-width="1.7" stroke-linecap="round" fill="none"/>` +
    whaleEye +
    '</g>'
  )
}

function drawPhantom(state: ProceduralBotState, f: FrameState): string {
  // Persona 5 Phantom Thieves Pop-Graffiti Procedural Sprite
  const ink = '#0a0a0e'
  const crim = '#e60012'
  const white = '#ffffff'
  const yellow = '#ffe600'

  const bounce = Math.sin(f.t * (state === 'working' ? 8.5 : 4.2)) * 2.6
  const sway = (-6 + f.tilt * 0.65 + Math.sin(f.t * 2.8) * 2.4).toFixed(1)
  const starSpin = ((f.t * (state === 'working' ? 90 : 32)) % 360).toFixed(1)
  const cx = 50 + f.yaw * 3
  const cy = 50 + bounce
  const eyeSlide = f.eyeX * 3.2
  const eyeScaleY = Math.max(0.18, 1 - f.blink * 0.9)

  // Rotating crimson jagged 5-point Phantom Star backdrop
  const starPts = '50,12 60,36 86,38 66,54 73,80 50,65 27,80 34,54 14,38 40,36'

  let stateFx = ''
  if (state === 'thinking') {
    const qBob = (Math.sin(f.t * 5) * 3).toFixed(1)
    stateFx =
      `<g transform="translate(86 ${(24 + Number(qBob)).toFixed(1)}) rotate(11)">` +
      `<polygon points="-10,-12 12,-10 10,12 -12,10" fill="${ink}"/>` +
      `<polygon points="-8,-10 10,-8 8,10 -10,8" fill="${yellow}"/>` +
      `<text x="-4" y="5" font-size="14" font-weight="900" font-style="italic" fill="${ink}">?</text>` +
      '</g>' +
      `<polygon points="18,74 21,80 28,81 22.5,85 24,91 18,87.5 12,91 13.5,85 8,81 15,80" fill="${white}" stroke="${ink}" stroke-width="1.8"/>`
  } else if (state === 'searching') {
    // Metaverse crimson lock-on radar reticle sweeping
    const rx = (50 + Math.sin(f.t * 4.4) * 26).toFixed(1)
    const ry = (50 + Math.cos(f.t * 3.2) * 14).toFixed(1)
    stateFx =
      `<g transform="translate(${rx} ${ry})">` +
      `<polygon points="0,-13 13,0 0,13 -13,0" fill="none" stroke="${yellow}" stroke-width="2.4"/>` +
      `<line x1="-17" y1="0" x2="-7" y2="0" stroke="${white}" stroke-width="2"/>` +
      `<line x1="7" y1="0" x2="17" y2="0" stroke="${white}" stroke-width="2"/>` +
      `<circle cx="0" cy="0" r="3" fill="${crim}" stroke="${ink}" stroke-width="1.2"/>` +
      '</g>'
  } else if (state === 'working') {
    // Slanted P5 All-Out Attack comic slash bars + yellow action sparks
    const s1 = ((f.t * 45) % 24)
    const s2 = (((f.t * 45) + 12) % 24)
    stateFx =
      `<polygon points="${(78 + s1 * 0.4).toFixed(1)},18 ${(98 + s1 * 0.4).toFixed(1)},12 ${(94 + s1 * 0.4).toFixed(1)},21 ${(74 + s1 * 0.4).toFixed(1)},26" fill="${yellow}" stroke="${ink}" stroke-width="1.6"/>` +
      `<polygon points="${(76 + s2 * 0.35).toFixed(1)},68 ${(100 + s2 * 0.35).toFixed(1)},60 ${(96 + s2 * 0.35).toFixed(1)},70 ${(72 + s2 * 0.35).toFixed(1)},77" fill="${white}" stroke="${ink}" stroke-width="1.6"/>` +
      `<polygon points="10,22 24,14 21,23 8,30" fill="${crim}" stroke="${ink}" stroke-width="1.5"/>`
  } else if (state === 'phone') {
    // Popping P5 SNS red speech card
    const pop = 0.85 + Math.max(0, Math.sin(f.t * 5.2)) * 0.22
    stateFx =
      `<g transform="translate(87 42) scale(${pop.toFixed(2)}) rotate(8)">` +
      `<polygon points="-14,-14 14,-16 12,10 0,10 -8,18 -5,10 -14,10" fill="${ink}"/>` +
      `<polygon points="-11,-11 11,-13 9,7 -1,7 -5,12 -3,7 -11,7" fill="${crim}"/>` +
      `<rect x="-8" y="-6" width="14" height="3.2" fill="${white}"/>` +
      `<rect x="-8" y="0" width="9" height="3" fill="${yellow}"/>` +
      '</g>'
  } else {
    // Explosive Calling Card [!] Flash
    const pulse = (1 + Math.sin(f.t * 7) * 0.08).toFixed(2)
    stateFx =
      `<g transform="translate(88 26) scale(${pulse}) rotate(12)">` +
      `<polygon points="-11,-15 12,-13 10,14 -12,12" fill="${ink}"/>` +
      `<polygon points="-8.5,-12.5 9.5,-10.5 7.8,11.5 -9.5,9.5" fill="${crim}"/>` +
      `<polygon points="-2.5,-9 3.5,-9 2,2 -1.5,2" fill="${yellow}"/>` +
      `<rect x="-2" y="4.5" width="4.2" height="4.2" fill="${white}"/>` +
      '</g>'
  }

  return (
    `<g transform="translate(50 52) rotate(${starSpin}) translate(-50 -52)">` +
    `<polygon points="${starPts}" fill="${ink}" transform="translate(3 3)"/>` +
    `<polygon points="${starPts}" fill="${crim}" stroke="${ink}" stroke-width="2.6"/>` +
    '</g>' +
    `<g transform="translate(${cx.toFixed(1)} ${cy.toFixed(1)}) rotate(${sway}) translate(-50 -50)">` +
    // Tilted Phantom Top-Hat silhouette behind mask
    `<polygon points="31,38 37,16 66,15 72,36 81,35 79,42 22,45 21,39" fill="${ink}"/>` +
    `<polygon points="35,33 69,31 70,36 34,38" fill="${crim}"/>` +
    `<polygon points="36,31 68,29 69,32 35,34" fill="${yellow}"/>` +
    // Iconic White Masquerade Mask with sharp upswept wingtips
    `<polygon points="50,47 64,41 85,36 78,54 71,65 59,68 50,62 41,68 29,65 22,54 15,36 36,41" fill="${ink}" transform="translate(3 3)"/>` +
    `<polygon points="50,47 64,41 85,36 78,54 71,65 59,68 50,62 41,68 29,65 22,54 15,36 36,41" fill="${white}" stroke="${ink}" stroke-width="2.8" stroke-linejoin="miter"/>` +
    // Sharp angular eye cutouts with animated crimson iris flash
    `<g transform="translate(0 54) scale(1 ${eyeScaleY.toFixed(2)}) translate(0 -54)">` +
    `<polygon points="27,48 44,52 41,59 30,57" fill="${ink}"/>` +
    `<polygon points="73,48 56,52 59,59 70,57" fill="${ink}"/>` +
    `<polygon points="${(32 + eyeSlide).toFixed(1)},51 ${(41 + eyeSlide).toFixed(1)},53 ${(39 + eyeSlide).toFixed(1)},56.5 ${(33 + eyeSlide).toFixed(1)},55.5" fill="${crim}"/>` +
    `<polygon points="${(68 + eyeSlide).toFixed(1)},51 ${(59 + eyeSlide).toFixed(1)},53 ${(61 + eyeSlide).toFixed(1)},56.5 ${(67 + eyeSlide).toFixed(1)},55.5" fill="${crim}"/>` +
    `<circle cx="${(37 + eyeSlide).toFixed(1)}" cy="54" r="1.5" fill="${white}"/>` +
    `<circle cx="${(63 + eyeSlide).toFixed(1)}" cy="54" r="1.5" fill="${white}"/>` +
    '</g>' +
    '</g>' +
    stateFx
  )
}

function drawPixel(state: ProceduralBotState, f: FrameState): string {
  // Final Fantasy × Yoshitaka Amano 16-Bit Floating Faceted Crystal & Filigree Sprite
  const ink = '#070a1c'
  const gold = '#d8b467'
  const goldHi = '#f5e2a6'
  const goldDark = '#946e2c'
  const crim = '#c9484c'
  const cTopL = state === 'confirm' ? '#fff7d6' : '#dff2ff'
  const cTopR = state === 'confirm' ? '#f5e2a6' : '#8eceff'
  const cBotL = state === 'confirm' ? '#d8b467' : '#385bc2'
  const cBotR = state === 'confirm' ? '#946e2c' : '#14276e'

  // Authentic stepped 16-bit levitation cadence (gentle float, snappier while working)
  const stepRate = state === 'working' ? 6 : 3
  const floatY = [0, -2, -3, -2, 0, 1][Math.floor(f.t * stepRate) % 6]
  const cx = 52
  const cy = 44 + floatY

  // Classic Amano golden crescent cradle beneath the crystal
  const crescent =
    `<rect x="${cx - 18}" y="76" width="36" height="3" fill="${goldDark}" opacity="0.55"/>` +
    `<rect x="${cx - 14}" y="79" width="28" height="3" fill="${gold}" opacity="0.72"/>` +
    `<rect x="${cx - 8}" y="82" width="16" height="2" fill="${goldHi}" opacity="0.85"/>`

  // Stepped 16-bit faceted sapphire crystal (32x46 silhouette centered at cx, cy)
  const crystal =
    `<polygon points="${cx},${cy - 24} ${cx + 15},${cy} ${cx},${cy + 24} ${cx - 15},${cy}" fill="${ink}"/>` +
    `<polygon points="${cx},${cy - 21} ${cx},${cy} ${cx - 12},${cy}" fill="${cTopL}"/>` +
    `<polygon points="${cx},${cy - 21} ${cx + 12},${cy} ${cx},${cy}" fill="${cTopR}"/>` +
    `<polygon points="${cx},${cy} ${cx},${cy + 21} ${cx - 12},${cy}" fill="${cBotL}"/>` +
    `<polygon points="${cx},${cy} ${cx + 12},${cy} ${cx},${cy + 21}" fill="${cBotR}"/>` +
    `<rect x="${cx - 4}" y="${cy - 12}" width="3" height="8" fill="#ffffff" opacity="0.85"/>` +
    `<rect x="${cx - 2}" y="${cy - 15}" width="2" height="3" fill="#ffffff" opacity="0.7"/>` +
    `<rect x="${cx - 2}" y="${cy - 28}" width="4" height="2" fill="${goldHi}"/>` +
    `<rect x="${cx - 2}" y="${cy + 26}" width="4" height="2" fill="${gold}"/>`

  // Delicate Amano filigree wing-filaments flanking the crystal
  const wingShift = Math.floor(f.t * 3) % 2
  const wings =
    `<rect x="${cx - 24}" y="${cy - 4 + wingShift}" width="6" height="2" fill="${gold}"/>` +
    `<rect x="${cx - 28}" y="${cy - 8 + wingShift}" width="5" height="2" fill="${goldHi}"/>` +
    `<rect x="${cx - 22}" y="${cy + 2 + wingShift}" width="4" height="2" fill="${crim}"/>` +
    `<rect x="${cx + 18}" y="${cy - 4 - wingShift}" width="6" height="2" fill="${gold}"/>` +
    `<rect x="${cx + 23}" y="${cy - 8 - wingShift}" width="5" height="2" fill="${goldHi}"/>` +
    `<rect x="${cx + 18}" y="${cy + 2 - wingShift}" width="4" height="2" fill="${crim}"/>`

  let stateFx = ''
  if (state === 'thinking') {
    // Orbiting Amano 4-point starlight motes around the crystal
    const ph = Math.floor(f.t * 4) % 4
    const s1x = 18 + (ph === 1 ? 2 : 0)
    const s1y = 22 + (ph % 2) * -3
    const s2x = 86
    const s2y = 28 + ((ph + 1) % 2) * -3
    const s3x = 82
    const s3y = 64 + (ph % 2) * 2
    stateFx =
      `<rect x="${s1x}" y="${s1y - 4}" width="2" height="10" fill="${goldHi}"/>` +
      `<rect x="${s1x - 4}" y="${s1y}" width="10" height="2" fill="${goldHi}"/>` +
      `<rect x="${s2x}" y="${s2y - 3}" width="2" height="8" fill="${cTopR}"/>` +
      `<rect x="${s2x - 3}" y="${s2y}" width="8" height="2" fill="${cTopR}"/>` +
      `<rect x="${s3x}" y="${s3y}" width="4" height="4" fill="${gold}" opacity="${ph % 2 === 0 ? 1 : 0.45}"/>`
  } else if (state === 'searching') {
    // Classic FF Airship / World-Map Astrolabe Compass sweep
    const step = Math.floor(f.t * 8) % 8
    const ang = (step * Math.PI) / 4
    const rx = Math.round(cx + Math.cos(ang) * 28)
    const ry = Math.round(cy + Math.sin(ang) * 20)
    stateFx =
      `<rect x="${cx - 34}" y="${cy - 1}" width="68" height="2" fill="${gold}" opacity="0.28"/>` +
      `<rect x="${cx - 1}" y="${cy - 28}" width="2" height="56" fill="${gold}" opacity="0.28"/>` +
      `<rect x="${rx - 3}" y="${ry - 3}" width="6" height="6" fill="${goldHi}" stroke="${ink}" stroke-width="1.5"/>` +
      `<rect x="86" y="16" width="8" height="2" fill="${cTopR}" opacity="${step % 2 === 0 ? 1 : 0.35}"/>` +
      `<rect x="89" y="13" width="2" height="8" fill="${cTopR}" opacity="${step % 2 === 0 ? 1 : 0.35}"/>`
  } else if (state === 'working') {
    // Classic FF Active Time Battle (ATB) Gauge charging + rising magic runes
    const atbFill = 6 + ((Math.floor(f.t * 14) % 10) * 5)
    const r1y = 54 - ((Math.floor(f.t * 6) % 5) * 8)
    const r2y = 60 - (((Math.floor(f.t * 6) + 2) % 5) * 8)
    stateFx =
      `<rect x="82" y="${r1y}" width="6" height="6" fill="${cTopR}" stroke="${ink}" stroke-width="1.2"/>` +
      `<rect x="92" y="${r2y}" width="5" height="5" fill="${goldHi}" stroke="${ink}" stroke-width="1.2"/>` +
      `<rect x="16" y="${r2y + 4}" width="5" height="5" fill="${crim}" stroke="${ink}" stroke-width="1.2"/>` +
      `<rect x="24" y="84" width="58" height="9" fill="#060a1e" stroke="#e6dec8" stroke-width="2"/>` +
      `<rect x="26" y="86" width="${atbFill}" height="5" fill="${atbFill > 42 ? goldHi : cTopR}"/>`
  } else if (state === 'phone') {
    // Classic FF White-Gloved Pointer Cursor tapping a miniature royal-cobalt command window
    const tap = Math.floor(f.t * 4) % 2
    const gx = 74 - tap * 4
    const gy = 38 + (Math.floor(f.t * 2) % 2) * 14
    stateFx =
      `<rect x="82" y="28" width="22" height="38" fill="#132568" stroke="#e6dec8" stroke-width="2"/>` +
      `<rect x="86" y="34" width="14" height="3" fill="${tap === 0 ? goldHi : cTopR}"/>` +
      `<rect x="86" y="42" width="10" height="3" fill="#9fd3ff" opacity="0.7"/>` +
      `<rect x="86" y="50" width="12" height="3" fill="${tap === 1 ? goldHi : '#9fd3ff'}"/>` +
      `<rect x="${gx}" y="${gy}" width="11" height="6" fill="#f7f2e5" stroke="${ink}" stroke-width="1.5"/>` +
      `<rect x="${gx - 3}" y="${gy + 1}" width="3" height="4" fill="${gold}"/>`
  } else {
    // Golden FF Fanfare Bloom + [!]-diamond alert
    const blinkOn = Math.floor(f.t * 3) % 2 === 0
    const ey = 14 + (blinkOn ? -2 : 0)
    stateFx =
      `<rect x="18" y="${ey + 4}" width="2" height="10" fill="${goldHi}"/>` +
      `<rect x="14" y="${ey + 8}" width="10" height="2" fill="${goldHi}"/>` +
      `<rect x="82" y="${ey}" width="16" height="20" fill="${goldHi}" stroke="${ink}" stroke-width="2"/>` +
      `<rect x="88" y="${ey + 3}" width="4" height="8" fill="${ink}"/>` +
      `<rect x="88" y="${ey + 13}" width="4" height="4" fill="${crim}"/>`
  }

  return (
    '<g shape-rendering="crispEdges">' +
    crescent +
    wings +
    crystal +
    stateFx +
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
            : style === 'phantom'
              ? drawPhantom(state, f)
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
