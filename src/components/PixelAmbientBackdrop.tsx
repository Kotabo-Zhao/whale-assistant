import { useEffect, useRef } from 'react'

const AMBIENT_STARS = [
  { x: 18, y: 44, p: 0, big: true, c: '#f5e2a6' },
  { x: 64, y: 28, p: 1, big: false, c: '#9fd3ff' },
  { x: 142, y: 38, p: 2, big: true, c: '#ffffff' },
  { x: 176, y: 66, p: 3, big: false, c: '#d8b467' },
  { x: 34, y: 112, p: 2, big: false, c: '#9fd3ff' },
  { x: 162, y: 128, p: 0, big: true, c: '#f5e2a6' },
  { x: 24, y: 248, p: 1, big: false, c: '#9fd3ff' },
  { x: 168, y: 274, p: 2, big: true, c: '#d8b467' },
  { x: 94, y: 318, p: 3, big: false, c: '#ffffff' },
  { x: 46, y: 344, p: 0, big: false, c: '#9fd3ff' },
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

/**
 * 像素主题低干扰动态画卷背景层：
 * - 暗色：星穹魔导夜（4 阶 16-Bit 天空色带 + Bayer 抖动接缝 + 闪烁十字星 + 缓慢云海剪影）
 * - 浅色：天野羊皮纸古海图（经纬格 + 右下角古董金像素罗盘水印 + 细像素海浪纹）
 */
export function PixelAmbientBackdrop() {
  const canvasRef = useRef<HTMLCanvasElement | null>(null)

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

    const reduced = prefersReducedMotion()
    let tick = 0
    let rafId = 0
    let active = true
    let inFrame = false

    const renderFrame = () => {
      const w = canvas.width
      const h = canvas.height
      drawCtx.clearRect(0, 0, w, h)

      if (isDarkTheme()) {
        const bands = ['#060917', '#080e24', '#0b1434', '#0f1c47', '#0a1230']
        const bh = Math.ceil(h / bands.length)
        bands.forEach((col, i) => {
          drawCtx.fillStyle = col
          drawCtx.fillRect(0, i * bh, w, bh)
          if (i > 0) {
            drawCtx.fillStyle = bands[i - 1]
            for (let x = 0; x < w; x += 4) {
              drawCtx.fillRect(x, i * bh, 2, 1)
              drawCtx.fillRect(x + 2, i * bh + 2, 2, 1)
            }
          }
        })

        AMBIENT_STARS.forEach(s => {
          const f = reduced ? 2 : (Math.floor(tick / 14) + s.p) % 4
          drawCtx.fillStyle = s.c
          if (f === 0) {
            drawCtx.fillRect(s.x, s.y, 1, 1)
          } else if (f === 1 || f === 3 || !s.big) {
            drawCtx.fillRect(s.x, s.y - 1, 1, 3)
            drawCtx.fillRect(s.x - 1, s.y, 3, 1)
          } else {
            drawCtx.fillRect(s.x, s.y - 2, 1, 5)
            drawCtx.fillRect(s.x - 2, s.y, 5, 1)
            drawCtx.fillStyle = '#ffffff'
            drawCtx.fillRect(s.x, s.y, 1, 1)
          }
        })

        const shift = reduced ? 0 : Math.floor(tick / 10) % w
        drawCtx.fillStyle = '#142357'
        for (let k = -1; k <= 1; k++) {
          const ox = k * w - shift
          drawCtx.fillRect(ox + 10, h - 54, 48, 8)
          drawCtx.fillRect(ox + 18, h - 58, 30, 4)
          drawCtx.fillRect(ox + 82, h - 46, 56, 8)
          drawCtx.fillRect(ox + 94, h - 51, 32, 5)
          drawCtx.fillRect(ox + 148, h - 52, 42, 7)
        }
      } else {
        drawCtx.fillStyle = '#f4ede0'
        drawCtx.fillRect(0, 0, w, h)

        drawCtx.fillStyle = 'rgba(30, 39, 82, 0.06)'
        for (let x = 16; x < w; x += 24) drawCtx.fillRect(x, 0, 1, h)
        for (let y = 24; y < h; y += 24) drawCtx.fillRect(0, y, w, 1)

        const cx = w - 38
        const cy = h - 78
        drawCtx.fillStyle = 'rgba(197, 155, 66, 0.28)'
        drawCtx.fillRect(cx - 18, cy, 37, 1)
        drawCtx.fillRect(cx, cy - 18, 1, 37)
        for (let r = 1; r <= 12; r++) {
          drawCtx.fillRect(cx - r, cy - r, 1, 1)
          drawCtx.fillRect(cx + r, cy - r, 1, 1)
          drawCtx.fillRect(cx - r, cy + r, 1, 1)
          drawCtx.fillRect(cx + r, cy + r, 1, 1)
        }
        drawCtx.fillStyle = 'rgba(30, 39, 82, 0.15)'
        drawCtx.fillRect(cx - 4, cy - 4, 9, 9)
        drawCtx.fillStyle = '#f4ede0'
        drawCtx.fillRect(cx - 2, cy - 2, 5, 5)
        drawCtx.fillStyle = 'rgba(197, 155, 66, 0.42)'
        drawCtx.fillRect(cx - 1, cy - 1, 3, 3)

        drawCtx.fillStyle = 'rgba(33, 60, 145, 0.14)'
        const wShift = reduced ? 0 : Math.floor(tick / 14) % 16
        for (let x = -16; x < w + 16; x += 16) {
          drawCtx.fillRect(x + wShift, h - 52, 6, 1)
          drawCtx.fillRect(x + wShift + 6, h - 53, 4, 1)
          drawCtx.fillRect(x + wShift + 10, h - 52, 4, 1)
        }
      }
    }

    let lastDraw = 0
    const step = (now: number) => {
      if (!active || inFrame) return
      inFrame = true
      if (!document.hidden && (lastDraw === 0 || now - lastDraw >= 125)) {
        lastDraw = now
        tick += 5
        renderFrame()
      }
      inFrame = false
      if (active && !reduced && typeof window.requestAnimationFrame === 'function') {
        rafId = window.requestAnimationFrame(step)
      }
    }

    const observer = typeof MutationObserver !== 'undefined'
      ? new MutationObserver(() => { if (active) renderFrame() })
      : null
    observer?.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })

    renderFrame()
    if (!reduced && typeof window.requestAnimationFrame === 'function') {
      rafId = window.requestAnimationFrame(step)
    }

    return () => {
      active = false
      observer?.disconnect()
      if (rafId && typeof window.cancelAnimationFrame === 'function') {
        window.cancelAnimationFrame(rafId)
      }
    }
  }, [])

  return (
    <div className="app-background whale-pixel-ambient-bg" aria-hidden="true">
      <canvas ref={canvasRef} className="whale-pixel-ambient-canvas" width={196} height={385} />
    </div>
  )
}
