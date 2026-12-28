import { execFileSync } from 'node:child_process'

export const chartPath = 'docs/images/star-download-history.svg'
export const historyPath = 'docs/stats/downloads.csv'
export const day = date => Date.parse(date) / 86_400_000
const oldHeader = 'date_utc,downloads,daily_delta,interval_days,net_change,stars,apk_downloads,captured_at_utc,source'
const header = oldHeader + ',apk_daily_delta,apk_net_change'
const sourcePrefix = repo => `https://github.com/${repo}/blob/`
const api = repo => `https://api.github.com/repos/${repo}/releases`

export function validate(row, repo) {
  const { date, downloads, stars, apk, captured, source } = row
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || new Date(date).toISOString().slice(0, 10) !== date)
    throw new Error(`Invalid UTC date: ${date}`)
  const count = n => Number.isSafeInteger(n) && n >= 0
  if (!count(downloads) || !count(stars)) throw new Error(`Invalid counters on ${date}`)
  if (source === api(repo)) {
    if (!count(apk) || apk > downloads || !captured.startsWith(date + 'T') ||
        new Date(captured).toISOString() !== captured) throw new Error(`Invalid API snapshot on ${date}`)
  } else {
    const sha = source.slice(sourcePrefix(repo).length, sourcePrefix(repo).length + 40)
    if (!/^[a-f0-9]{40}$/.test(sha) || source !== sourcePrefix(repo) + sha + '/' + chartPath ||
        apk !== null || captured !== '') throw new Error(`Invalid source or wrong repository on ${date}`)
  }
  return row
}

// 只比较相邻 UTC 日期。区间净变化保留负值，日增量不能用负数或零冒充。
export function derive(rows) {
  return rows.map((row, i) => {
    const prev = rows[i - 1]
    const days = prev ? day(row.date) - day(prev.date) : null
    if (prev && !(days > 0)) throw new Error('Duplicate or unordered dates')
    const net = prev ? row.downloads - prev.downloads : null
    // 两端都必须有独立 APK 观测。全附件数量或其变化无法推算 APK 历史。
    const apkNet = prev?.apk != null && row.apk != null ? row.apk - prev.apk : null
    const apkDaily = days === 1 && apkNet !== null && apkNet >= 0 ? apkNet : null
    return { ...row, days, net, daily: days === 1 && net >= 0 ? net : null, apkNet, apkDaily }
  })
}

function serialize(rows, schema) {
  const lines = derive(rows).map(r => {
    const fields = [r.date, r.downloads, r.daily, r.days, r.net, r.stars, r.apk, r.captured, r.source]
    if (schema === header) fields.push(r.apkDaily, r.apkNet)
    return fields.join(',')
  })
  return [schema, ...lines].join('\n') + '\n'
}

export const csv = rows => serialize(rows, header)

export function readCsv(input, repo) {
  const text = input.replaceAll('\r\n', '\n')
  const lines = text.trimEnd().split('\n')
  const schema = lines.shift()
  if (![oldHeader, header].includes(schema) || !lines.length) throw new Error('Missing CSV header or snapshots')
  const rows = lines.map(line => {
    const [date, downloads, , , , stars, apk, captured, source] = line.split(',')
    return validate({ date, downloads: Number(downloads), stars: Number(stars),
      apk: apk === '' ? null : Number(apk), captured, source }, repo)
  })
  if (serialize(rows, schema) !== text) throw new Error('Noncanonical CSV or inconsistent deltas')
  return rows
}

export function upsert(rows, next) {
  const last = rows.at(-1)
  if (!last || last.date < next.date) return [...rows, next]
  if (last.date > next.date || last.captured > next.captured) throw new Error('Stale snapshot')
  if (['downloads', 'stars', 'apk'].every(k => last[k] === next[k])) return rows
  return [...rows.slice(0, -1), next]
}

// 旧图只有日期，没有抓取时刻。核对标题、无障碍说明和可见数字，不解析曲线坐标。
export function legacy(svg, repo, sha) {
  if (!svg.includes(`<title>星标与下载量累计（${repo}）</title>`)) return null
  const match = svg.match(/aria-label="星标数与下载量累计折线图：星标 ([\d,]+)、下载 ([\d,]+)（数据抓取于 (\d{4}-\d{2}-\d{2})）"/)
  const values = [...svg.matchAll(/<text [^>]*class="metric"[^>]*>([\d,]+)<\/text>/g)]
  if (!match || values[0]?.[1] !== match[1] || values[1]?.[1] !== match[2] ||
      !svg.includes(`>抓取于 ${match[3]}</text>`)) throw new Error(`Inconsistent SVG at ${sha}`)
  const parse = s => Number(s.replaceAll(',', ''))
  return validate({ date: match[3], stars: parse(match[1]), downloads: parse(match[2]),
    apk: null, captured: '', source: sourcePrefix(repo) + sha + '/' + chartPath }, repo)
}

const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).trim()
const fromCommit = (repo, sha) => legacy(git('show', sha + ':' + chartPath), repo, sha)

export function recover(rows, repo) {
  if (git('rev-parse', '--is-shallow-repository') !== 'false') throw new Error('Full Git history required')
  const commits = git('log', '--reverse', '--topo-order', '--format=%H', '--diff-filter=AM',
    '-G星标数与下载量累计折线图', '--', chartPath)
  const found = new Map()
  for (const sha of commits.split('\n').filter(Boolean)) {
    const row = fromCommit(repo, sha)
    if (row) found.set(row.date, row)
  }
  if (!found.size) throw new Error('No matching legacy charts')
  // 已归档的 API 快照优先。冲突的旧图来源需要人工核对。
  for (const row of rows) {
    const old = found.get(row.date)
    if (old && !row.captured && (old.downloads !== row.downloads || old.stars !== row.stars))
      throw new Error(`Conflicting legacy totals on ${row.date}`)
    found.set(row.date, row)
  }
  return [...found.values()].sort((a, b) => a.date.localeCompare(b.date))
}

export function verify(rows, repo) {
  for (const row of rows.filter(r => !r.captured)) {
    const original = fromCommit(repo, row.source.split('/')[6])
    if (!original || csv([original]) !== csv([row])) throw new Error(`Source mismatch: ${row.date}`)
  }
}

export async function snapshot(repo, token, request = fetch) {
  const root = `https://api.github.com/repos/${repo}`
  async function get(url) {
    const res = await request(url, {
      headers: { accept: 'application/vnd.github+json', authorization: `Bearer ${token}` },
      signal: AbortSignal.timeout(30_000),
    })
    if (!res.ok) throw new Error(`GitHub HTTP ${res.status}: ${url}`)
    return res.json()
  }
  async function list(url) {
    const items = []
    const ids = new Set()
    for (let page = 1; ; page++) {
      const batch = await get(`${url}?per_page=100&page=${page}`)
      if (!Array.isArray(batch)) throw new Error('Invalid page')
      for (const item of batch) {
        if (!Number.isSafeInteger(item.id) || ids.has(item.id)) throw new Error('Invalid or duplicate id')
        ids.add(item.id)
        items.push(item)
      }
      if (batch.length < 100) return items
    }
  }

  const [meta, releases] = await Promise.all([get(root), list(api(repo))])
  if (meta.full_name?.toLowerCase() !== repo.toLowerCase()) throw new Error('Wrong repository')
  let downloads = 0
  let apk = 0
  const seen = new Set()
  for (const release of releases) {
    if (release.draft === true || release.published_at === null) continue
    if (release.draft !== false || !release.published_at || !Array.isArray(release.assets))
      throw new Error('Invalid release')
    const assets = release.assets.length >= 30
      ? await list(`${root}/releases/${release.id}/assets`) : release.assets
    if (assets.length < release.assets.length) throw new Error('Incomplete asset list')
    for (const asset of assets) {
      if (!Number.isSafeInteger(asset.id) || seen.has(asset.id) || !asset.name ||
          !Number.isSafeInteger(asset.download_count) || asset.download_count < 0)
        throw new Error('Invalid or duplicate asset')
      seen.add(asset.id)
      downloads += asset.download_count
      if (/\.apk$/i.test(asset.name)) apk += asset.download_count
    }
  }
  const captured = new Date().toISOString()
  return validate({ date: captured.slice(0, 10), downloads, stars: meta.stargazers_count,
    apk, captured, source: api(repo) }, repo)
}
