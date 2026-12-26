import { useEffect, useRef, useState } from 'react'
import { t, useLanguage } from '../i18n'
import idleStripUrl from '../assets/pixel-sprites/whale-maid-idle-4.webp'
import writingStripUrl from '../assets/pixel-sprites/whale-maid-writing-4.webp'
import celebrateStripUrl from '../assets/pixel-sprites/whale-maid-celebrate-4.webp'

const POSES = [
  { key: 'idle', label: '待机', src: idleStripUrl },
  { key: 'writing', label: '施法', src: writingStripUrl },
  { key: 'celebrate', label: '欢呼', src: celebrateStripUrl },
] as const

function isDarkTheme(): boolean {
  if (typeof document === 'undefined') return false
  return document.documentElement.dataset.theme === 'dark'
}

function prefersReducedMotion(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return false
  try {
    return window.matchMedia('(prefers-reduced-motion: reduce)').matches
  } catch {
    return false
  }
}

function drawCrossStar(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  frame: number,
  color: string,
): void {
  ctx.fillStyle = color
  if (frame === 0) {
    ctx.fillRect(x, y, 1, 1)
  } else if (frame === 1 || frame === 3) {
    ctx.fillRect(x, y - 1, 1, 3)
    ctx.fillRect(x - 1, y, 3, 1)
  } else {
    ctx.fillRect(x, y - 2, 1, 5)
    ctx.fillRect(x - 2, y, 5, 1)
    ctx.fillStyle = '#ffffff'
    ctx.fillRect(x, y, 1, 1)
  }
}

/**
 * 像素主题空态「16-Bit JRPG 浮空星石画卷」舞台。
 * 原生 192×86 像素画布配合最近邻渲染，直接驱动原版像素鲸鱼女仆娘 4 帧精灵，
 * 在 prefers-reduced-motion 或页面隐藏时自动停在静态首帧。
 */
export function PixelDioramaStage() {
  useLanguage()
  const canvasRef = useRef<HTMLCanvasElement | null>(null)
  const [poseIdx, setPoseIdx] = useState(0)
  const [dark, setDark] = useState(isDarkTheme)
  const [still, setStill] = useState(prefersReducedMotion)
  const poseIdxRef = useRef(poseIdx)
  poseIdxRef.current = poseIdx
  const renderRef = useRef<(() => void) | null>(null)

  useEffect(() => {
    if (typeof document === 'undefined' || typeof MutationObserver === 'undefined') return
    const media = window.matchMedia?.('(prefers-reduced-motion: reduce)')
    const sync = () => {
      setDark(isDarkTheme())
      setStill(prefersReducedMotion() || document.documentElement.dataset.powerProfile === 'eco')
    }
    sync()
    media?.addEventListener?.('change', sync)
    const observer = new MutationObserver(sync)
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'data-power-profile'] })
    return () => {
      observer.disconnect()
      media?.removeEventListener?.('change', sync)
    }
  }, [])

  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas) return
    let ctx: CanvasRenderingContext2D | null = null
    try {
      ctx = canvas.getContext('2d')
    } catch {
      return
    }
    if (!ctx) return
    const drawCtx = ctx
    drawCtx.imageSmoothingEnabled = false

    const sprites = POSES.map(pose => {
      const img = new window.Image()
      img.src = pose.src
      return img
    })

    const reduced = still
    let tick = 0
    let rafId = 0
    let active = true
    let wakeId = 0

    const renderFrame = () => {
      const w = canvas.width
      const h = canvas.height
      const isDark = isDarkTheme()
      drawCtx.clearRect(0, 0, w, h)

      // 1. 4-band stepped 16-bit sky with Bayer 2px dither seams
      const sky = isDark
        ? ['#070d26', '#0c1842', '#132563', '#1d3588']
        : ['#e8dec7', '#f0e7d4', '#f7f1e3', '#fbf7ec']
      const bandH = Math.ceil(h / sky.length)
      sky.forEach((col, i) => {
        drawCtx.fillStyle = col
        drawCtx.fillRect(0, i * bandH, w, bandH)
        if (i > 0) {
          drawCtx.fillStyle = sky[i - 1]
          for (let x = 0; x < w; x += 4) {
            drawCtx.fillRect(x, i * bandH, 2, 1)
            drawCtx.fillRect(x + 2, i * bandH + 1, 2, 1)
          }
        }
      })

      // Two stepped coastlines and a narrow reflection on the water.
      const skyDisc = isDark ? '#b3ddff' : '#ffcd77'
      drawCtx.fillStyle = skyDisc
      for (let dy = -9; dy <= 9; dy++) {
        const radius = Math.round(Math.sqrt(90 - dy * dy))
        drawCtx.fillRect(145 - radius, 34 + dy, radius * 2, 1)
      }
      for (let x = 0; x < w; x += 2) {
        const ridge = Math.round(43 + 9 * Math.sin(x / 11) + 4 * Math.sin(x / 4) + 2 * Math.sin(x))
        drawCtx.fillStyle = isDark ? '#324d91' : '#b7c7d1'
        drawCtx.fillRect(x, ridge, 2, 61 - ridge)
        const cliff = Math.round(54 + 5 * Math.sin(x / 8) - 12 * Math.pow(Math.abs(x - 96) / 96, 4))
        drawCtx.fillStyle = isDark ? '#112259' : '#829bae'
        drawCtx.fillRect(x, cliff, 2, 61 - cliff)
      }
      drawCtx.fillStyle = isDark ? '#172f66' : '#afced9'
      drawCtx.fillRect(0, 61, w, h - 61)
      for (let i = 0; i < 36; i++) {
        drawCtx.fillStyle = i % 3 ? (isDark ? '#4261aa' : '#d6e4e3') : skyDisc
        const x = i % 3 ? (i * 47) % w : 140 + Math.round(4 * Math.sin(i + tick / 26))
        drawCtx.fillRect(x, 62 + (i * 7) % 23, 4 + i % 9, 1)
      }

      // 2. Amano golden astral ring behind Whale Maid
      const cx = Math.floor(w / 2)
      const cy = 40
      drawCtx.fillStyle = isDark ? 'rgba(216, 180, 103, 0.22)' : 'rgba(197, 155, 66, 0.25)'
      for (let a = 0; a < 36; a++) {
        const rad = (a / 36) * Math.PI * 2
        drawCtx.fillRect(Math.round(cx + Math.cos(rad) * 28), Math.round(cy + Math.sin(rad) * 24), 2, 2)
      }

      // 3. Flanking floating crystal spires
      const spireShift = reduced ? 0 : Math.round(Math.sin(tick * 0.05) * 1.5)
      const drawSpire = (sx: number, sy: number) => {
        drawCtx.fillStyle = '#090c1f'
        drawCtx.fillRect(sx - 3, sy - 6, 7, 13)
        drawCtx.fillStyle = isDark ? '#5c7be0' : '#213c91'
        drawCtx.fillRect(sx - 2, sy - 5, 5, 11)
        drawCtx.fillStyle = isDark ? '#9fd3ff' : '#7ec2ff'
        drawCtx.fillRect(sx - 2, sy - 5, 2, 7)
        drawCtx.fillStyle = '#ffffff'
        drawCtx.fillRect(sx - 1, sy - 4, 1, 3)
      }
      drawSpire(30, 34 + spireShift)
      drawSpire(w - 31, 30 - spireShift)

      // 4. Drifting pixel clouds
      const cloudOffset = reduced ? 0 : Math.floor(tick / 8) % w
      drawCtx.fillStyle = isDark ? 'rgba(98, 130, 224, 0.35)' : 'rgba(33, 60, 145, 0.14)'
      for (let k = -1; k <= 1; k++) {
        const bx = k * w + cloudOffset
        drawCtx.fillRect(bx + 12, 62, 34, 4)
        drawCtx.fillRect(bx + 18, 59, 20, 3)
        drawCtx.fillRect(bx + 120, 56, 38, 4)
        drawCtx.fillRect(bx + 128, 53, 22, 3)
      }

      // 5. Floating starlight island pedestal
      const bob = reduced ? 0 : Math.round(Math.sin(tick * 0.06))
      const iy = 64 + bob
      drawCtx.fillStyle = isDark ? 'rgba(159, 211, 255, 0.25)' : 'rgba(30, 39, 82, 0.14)'
      drawCtx.fillRect(cx - 24, iy + 14, 48, 2)
      drawCtx.fillStyle = '#090c1f'
      drawCtx.fillRect(cx - 34, iy, 68, 7)
      drawCtx.fillRect(cx - 28, iy + 7, 56, 4)
      drawCtx.fillRect(cx - 18, iy + 11, 36, 3)
      drawCtx.fillRect(cx - 8, iy + 14, 16, 2)
      drawCtx.fillStyle = isDark ? '#243b8c' : '#8b7e66'
      drawCtx.fillRect(cx - 32, iy + 2, 64, 4)
      drawCtx.fillStyle = isDark ? '#142663' : '#6c604c'
      drawCtx.fillRect(cx - 26, iy + 6, 52, 4)
      drawCtx.fillRect(cx - 16, iy + 10, 32, 3)
      drawCtx.fillStyle = '#d8b467'
      drawCtx.fillRect(cx - 33, iy + 1, 66, 2)
      drawCtx.fillStyle = '#fff4cc'
      drawCtx.fillRect(cx - 28, iy + 1, 56, 1)
      drawCtx.fillStyle = '#9fd3ff'
      drawCtx.fillRect(cx - 2, iy + 6, 4, 3)
      drawCtx.fillStyle = '#ffffff'
      drawCtx.fillRect(cx - 1, iy + 6, 2, 1)

      // 6. Real 4-frame 16-Bit Pixel Whale Maid sprite
      const sprite = sprites[poseIdxRef.current]
      if (sprite && sprite.complete && sprite.naturalWidth > 0) {
        const frame = reduced ? 0 : Math.floor(tick / 10) % 4
        const drawSize = 56
        drawCtx.drawImage(
          sprite,
          frame * 128, 0, 128, 128,
          cx - Math.floor(drawSize / 2), iy - drawSize + 5,
          drawSize, drawSize,
        )
      }

      // 7. Foreground twinkling pixel cross stars
      const stars = [
        { x: 18, y: 18, p: 0, c: '#f5e2a6' },
        { x: 54, y: 24, p: 2, c: '#9fd3ff' },
        { x: 138, y: 20, p: 1, c: '#f5e2a6' },
        { x: 170, y: 42, p: 3, c: '#ffffff' },
      ]
      stars.forEach(s => {
        const f = reduced ? 2 : (Math.floor(tick / 12) + s.p) % 4
        drawCrossStar(drawCtx, s.x, s.y, f, isDark ? s.c : '#c59b42')
      })
    }

    const screen = canvas.closest('.whale-chat-screen')
    let visible = true
    const canDraw = () => active && visible && !reduced && !document.hidden &&
      !screen?.querySelector('dialog[open], .whale-chat-composer textarea:focus')
    const pause = () => {
      window.clearTimeout(wakeId)
      if (rafId) window.cancelAnimationFrame?.(rafId)
      wakeId = rafId = 0
    }
    const step = () => {
      rafId = 0
      if (!canDraw()) return
      tick += 4
      renderFrame()
      // The sprite needs about eight updates per second, not one callback per display frame.
      wakeId = window.setTimeout(resume, 110)
    }
    function resume() {
      pause()
      if (canDraw() && typeof window.requestAnimationFrame === 'function') {
        rafId = window.requestAnimationFrame(step)
      }
    }

    sprites.forEach(img => {
      img.onload = () => { if (active) renderFrame() }
    })

    renderRef.current = renderFrame
    renderFrame()
    if (!reduced) {
      document.addEventListener('visibilitychange', resume)
      screen?.addEventListener('focusin', resume)
      screen?.addEventListener('focusout', resume)
      screen?.addEventListener('close', resume, true)
      resume()
    }

    const observer = !reduced && typeof IntersectionObserver !== 'undefined'
      ? new IntersectionObserver(([entry]) => {
        if (!active || entry.isIntersecting === visible) return
        visible = entry.isIntersecting
        resume()
      }) : null
    observer?.observe(canvas)
    return () => {
      observer?.disconnect()
      active = false
      renderRef.current = null
      document.removeEventListener('visibilitychange', resume)
      screen?.removeEventListener('focusin', resume)
      screen?.removeEventListener('focusout', resume)
      screen?.removeEventListener('close', resume, true)
      pause()
    }
  }, [still])

  useEffect(() => {
    renderRef.current?.()
  }, [poseIdx, dark])

  const pose = POSES[poseIdx]

  return (
    <div className="whale-pixel-diorama">
      <canvas
        ref={canvasRef}
        className="whale-pixel-diorama-canvas"
        width={192}
        height={86}
        aria-hidden="true"
      />
      <div className="whale-pixel-diorama-hud">
        <span className="whale-pixel-diorama-tag">{dark ? 'ASTRAL SEA · 01' : 'VELLUM MAP · 01'}</span>
        <button
          type="button"
          className="whale-pixel-diorama-pose"
          onClick={() => setPoseIdx(idx => (idx + 1) % POSES.length)}
        >
          {t('动作')}: {t(pose.label)}
        </button>
      </div>
    </div>
  )
}
