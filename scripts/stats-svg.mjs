import { day, derive } from './stats-history.mjs'

const fmt = n => n.toLocaleString('en-US')
const round = n => Number(n.toFixed(2))
const blue = '#215ac4'
const teal = '#007c70'
const amber = '#ad6108'
const muted = '#53697d'
const ink = '#132f4a'

function scale(max) {
  const unit = 10 ** Math.max(0, Math.floor(Math.log10(Math.max(1, max / 4))))
  const step = [1, 1.25, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10]
    .map(k => k * unit).find(n => Number.isInteger(n) && n * 4 >= max)
  return step * 4
}

export function render(history, repo) {
  const latest = history.at(-1)
  const rows = derive(history).filter(r => day(latest.date) - day(r.date) < 60)
  const last = rows.at(-1)
  const start = day(rows[0].date)
  const span = day(last.date) - start
  const max = scale(Math.max(...rows.map(r => r.downloads)))
  const dailyMax = scale(Math.max(...rows.map(r => r.daily ?? 0)))
  const starMax = Math.max(1, ...rows.map(r => r.stars))
  const x = r => span ? round(84 + 792 * (day(r.date) - start) / span) : 480
  const y = r => round(294 - 148 * r.downloads / max)
  const barWidth = Math.min(24, 480 / (span || 1))
  const delta = r => r.daily === null ? '—' : (r.daily ? '+' : '') + fmt(r.daily)
  const title = `${repo} · ${last.date} UTC · 累计下载 ${fmt(last.downloads)} · 日增量 ${delta(last)} · 星标 ${fmt(last.stars)}`
  const parts = [
    `<svg xmlns="http://www.w3.org/2000/svg" width="940" height="544" viewBox="0 0 940 544" role="img" aria-label="${title}">`,
    `<title>${title}</title>`,
    '<desc>按 UTC 抓取日显示 Release 全部附件累计下载次数、相邻日期快照差及星标数。断线为缺测，横杠表示日增量未知，计数回落用橙色标注。下载次数不代表人数。</desc>',
    '<style>text{font-family:system-ui,"PingFang SC","Microsoft YaHei","Noto Sans CJK SC",sans-serif;font-variant-numeric:tabular-nums}</style>',
    '<rect x=".5" y=".5" width="939" height="543" rx="16" fill="#fff" stroke="#d6e0eb"/>',
  ]
  function label(left, top, value, size = 14, color = muted, anchor = 'start', weight = 400) {
    parts.push(`<text x="${left}" y="${top}" font-size="${size}" font-weight="${weight}" fill="${color}" text-anchor="${anchor}">${value}</text>`)
  }
  function panel(top, bottom, limit, steps) {
    for (let i = 0; i <= steps; i++) {
      const pos = bottom - (bottom - top) * i / steps
      parts.push(`<path d="M66 ${pos}H896" stroke="#dce6ee" stroke-dasharray="${i ? '3 4' : 'none'}"/>`)
      const tick = fmt(limit * i / steps)
      label(57, pos + 4, tick, Math.min(12, 80 / tick.length), muted, 'end')
    }
  }
  const metric = (left, name, value, color) => {
    label(left, 34, name, 14, muted, 'start', 500)
    label(left, 73, value, Math.min(34, 280 / value.length), color, 'start', 700)
  }
  metric(36, '累计下载（次）', fmt(last.downloads), blue)
  metric(248, '最新日增量', delta(last), teal)
  metric(462, '星标', fmt(last.stars), amber)
  label(902, 35, '抓取日期  /  UTC', 13, muted, 'end')
  label(902, 68, last.date, 23, ink, 'end', 600)
  parts.push('<path d="M36 94H904" stroke="#dce6ee"/>')
  label(36, 119, '累计下载', 16, ink, 'start', 600)
  label(902, 119, `${rows[0].date} 至 ${last.date}  ·  ${rows.length} 份快照`, 13, muted, 'end')
  panel(146, 294, max, 4)
  label(36, 332, '每日增量', 16, ink, 'start', 600)
  label(902, 332, '相邻两个抓取日的计数之差', 13, muted, 'end')
  panel(361, 457, dailyMax, 2)

  const starX = p => round(595 + (span ? (x(p) - 84) / 792 : 0.5) * 95)
  const starY = p => round(72 - 36 * p.stars / starMax)
  const stars = rows.map((r, i) => i && r.days === 1
    ? `H${starX(r)}V${starY(r)}` : `M${starX(r)} ${starY(r)}`).join('')
  parts.push(`<path d="${stars}" fill="none" stroke="${amber}" stroke-width="2"/>`)
  for (const [i, r] of rows.entries()) {
    const left = x(r)
    const prev = rows[i - 1]
    const drop = r.net < 0
    const color = drop ? amber : blue
    parts.push(`<g><title>${r.date} · 下载 ${fmt(r.downloads)} · 日增量 ${delta(r)} · 星标 ${r.stars}${r.net === null ? '' : ' · ' + r.days + ' 天净变化 ' + r.net}</title>`)
    if (prev && r.days === 1) {
      parts.push(`<path d="M${x(prev)} ${y(prev)}L${left} ${y(r)}" fill="none" stroke="${color}" stroke-width="3"/>`)
    }
    if (!prev || r === last || r.days !== 1 || rows[i + 1]?.days !== 1)
      parts.push(`<circle cx="${starX(r)}" cy="${starY(r)}" r="2.5" fill="${amber}"/>`)
    parts.push(`<circle cx="${left}" cy="${y(r)}" r="${r === last ? 5 : 3.5}" fill="${color}" stroke="white" stroke-width="1.5"/>`)
    if (!prev || r === last)
      label(left, y(r) - 12, fmt(r.downloads), 14, color, 'middle', 650)

    if (r.daily === null) {
      label(left, 448, drop ? '↓' : '–', 14, drop ? amber : muted, 'middle', 600)
    } else {
      const h = round(96 * r.daily / dailyMax)
      const top = round(457 - h)
      if (r.daily > 0) {
        parts.push(`<rect x="${round(left - barWidth / 2)}" y="${top}" width="${round(barWidth)}" height="${h}" rx="2" fill="${teal}" opacity="${r === last ? 1 : 0.78}"/>`)
      } else {
        parts.push(`<circle cx="${left}" cy="457" r="2.5" fill="${teal}"/>`)
      }
      if ((span <= 25 && fmt(r.daily).length < 5) || r === last)
        label(left, top - 7, fmt(r.daily), 13, teal, 'middle', 600)
    }
    parts.push('</g>')
  }
  // 横轴按真实日距定位，刻度只选已有观测日期。
  let prior = -Infinity
  for (const r of rows) {
    if (r !== last && (x(r) - prior < 76 || x(last) - x(r) < 76)) continue
    label(x(r), 482, r.date.slice(5), 13, muted, 'middle')
    prior = x(r)
  }
  label(36, 521, '统计全部 Release 附件的下载次数，含重复和自动下载。', 13)
  label(902, 521, '断线为缺测   ·   – 未知   ·   ↓ 计数回落', 13, muted, 'end')
  return [...parts, '</svg>', ''].join('\n')
}
