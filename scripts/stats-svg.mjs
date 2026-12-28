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
  const recent = derive(history).filter(r => day(latest.date) - day(r.date) < 60)
  const last = recent.at(-1)
  const rows = recent.filter(r => r.apk !== null)
  const baseline = rows.length < 2
  const height = baseline ? 364 : 544
  const start = day(rows[0]?.date ?? last.date)
  const span = day(last.date) - start
  const max = scale(Math.max(0, ...rows.map(r => r.apk)))
  const dailyMax = scale(Math.max(0, ...rows.map(r => r.apkDaily ?? 0)))
  const starMax = Math.max(1, ...recent.map(r => r.stars))
  const x = r => span ? round(84 + 792 * (day(r.date) - start) / span) : 480
  const y = r => round(294 - 148 * r.apk / max)
  const barWidth = Math.min(24, 480 / (span || 1))
  const delta = r => r.apkDaily === null ? '—' : (r.apkDaily ? '+' : '') + fmt(r.apkDaily)
  const total = last.apk === null ? '—' : fmt(last.apk)
  const title = `${repo} · ${last.date} UTC · APK 累计下载 ${total} · APK 每日新增 ${delta(last)} · Star ${fmt(last.stars)}`
  const parts = [
    `<svg xmlns="http://www.w3.org/2000/svg" width="940" height="${height}" viewBox="0 0 940 ${height}" role="img" aria-label="${title}">`,
    `<title>${title}</title>`,
    '<desc>按 UTC 抓取日显示 Release 中 APK 的累计下载次数、相邻日期的 APK 净增量及 Star 数量。断线为缺测，横杠表示数据未知，计数回落用橙色标注。下载次数不代表人数。</desc>',
    '<style>text{font-family:system-ui,"PingFang SC","Microsoft YaHei","Noto Sans CJK SC",sans-serif;font-variant-numeric:tabular-nums}</style>',
    `<rect x=".5" y=".5" width="939" height="${height - 1}" rx="16" fill="#fff" stroke="#d6e0eb"/>`,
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
  metric(36, 'APK 累计下载（次）', total, blue)
  metric(248, 'APK 每日新增（次）', delta(last), teal)
  metric(462, 'Star 数量', fmt(last.stars), amber)
  label(902, 35, '抓取日期  /  UTC', 13, muted, 'end')
  label(902, 68, last.date, 23, ink, 'end', 600)
  parts.push('<path d="M36 94H904" stroke="#dce6ee"/>')
  // Star 有独立的历史，旧图中缺少 APK 分项的日期仍然可用于 Star。
  const first = day(recent[0].date)
  const period = day(last.date) - first
  const starX = p => round((baseline ? 84 : 595) +
    (period ? (day(p.date) - first) / period : 0.5) * (baseline ? 792 : 95))
  const starY = p => round(baseline ? 285 - 91 * p.stars / starMax : 72 - 36 * p.stars / starMax)
  const stars = recent.map((r, i) => i && r.days === 1
    ? `H${starX(r)}V${starY(r)}` : `M${starX(r)} ${starY(r)}`).join('')
  if (baseline) {
    parts.push('<rect x="36" y="109" width="868" height="42" rx="8" fill="#edf5ff"/>')
    label(53, 136, rows.length
      ? '首次记录 APK 累计下载量。取得相邻两天的快照后，这里将显示 APK 下载趋势和每日新增。'
      : '这段历史没有单独记录 APK 下载量，仅展示已核实的 Star 数量。', 15, ink)
    label(36, 179, 'Star 历史', 15, ink, 'start', 600)
    label(902, 179, `${recent.length} 份快照`, 13, muted, 'end')
    panel(194, 285, starMax, starMax % 2 === 0 ? 2 : 1)
    if (period) label(84, 309, recent[0].date, 13, muted, 'middle')
    label(starX(last), 309, last.date, 13, muted, 'middle')
  }
  parts.push(`<path d="${stars}" fill="none" stroke="${amber}" stroke-width="2"/>`)
  for (const [i, r] of recent.entries()) {
    if (baseline || !i || r === last || r.days !== 1 || recent[i + 1]?.days !== 1)
      parts.push(`<circle cx="${starX(r)}" cy="${starY(r)}" r="2.5" fill="${amber}"><title>${r.date} · Star ${r.stars}</title></circle>`)
  }
  label(36, height - 23, '只统计 APK 下载次数，含历史自动下载和重复下载。', 13)
  label(902, height - 23, '断线为缺测   ·   – 未知   ·   ↓ 计数回落', 13, muted, 'end')
  if (baseline) return [...parts, '</svg>', ''].join('\n')

  label(36, 119, 'APK 累计下载', 16, ink, 'start', 600)
  label(902, 119, `${rows[0].date} 至 ${last.date}  ·  ${rows.length} 份 APK 快照`, 13, muted, 'end')
  panel(146, 294, max, 4)
  label(36, 332, 'APK 每日新增', 16, ink, 'start', 600)
  label(902, 332, '相邻两个 UTC 抓取日的 APK 计数之差', 13, muted, 'end')
  panel(361, 457, dailyMax, 2)
  for (const [i, r] of rows.entries()) {
    const left = x(r)
    const prev = rows[i - 1]
    const drop = r.apkNet < 0
    const color = drop ? amber : blue
    parts.push(`<g><title>${r.date} · APK 下载 ${fmt(r.apk)} · 每日新增 ${delta(r)} · Star ${r.stars}${r.apkNet === null ? '' : ' · ' + r.days + ' 天净变化 ' + r.apkNet}</title>`)
    if (prev && day(r.date) - day(prev.date) === 1) {
      parts.push(`<path d="M${x(prev)} ${y(prev)}L${left} ${y(r)}" fill="none" stroke="${color}" stroke-width="3"/>`)
    }
    parts.push(`<circle cx="${left}" cy="${y(r)}" r="${r === last ? 5 : 3.5}" fill="${color}" stroke="white" stroke-width="1.5"/>`)
    if (!prev || r === last)
      label(left, y(r) - 12, fmt(r.apk), 14, color, 'middle', 650)

    if (r.apkDaily === null) {
      label(left, 448, drop ? '↓' : '–', 14, drop ? amber : muted, 'middle', 600)
    } else {
      const h = round(96 * r.apkDaily / dailyMax)
      const top = round(457 - h)
      if (r.apkDaily > 0) {
        parts.push(`<rect x="${round(left - barWidth / 2)}" y="${top}" width="${round(barWidth)}" height="${h}" rx="2" fill="${teal}" opacity="${r === last ? 1 : 0.78}"/>`)
      } else {
        parts.push(`<circle cx="${left}" cy="457" r="2.5" fill="${teal}"/>`)
      }
      if ((span <= 25 && fmt(r.apkDaily).length < 5) || r === last)
        label(left, top - 7, fmt(r.apkDaily), 13, teal, 'middle', 600)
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
  return [...parts, '</svg>', ''].join('\n')
}
