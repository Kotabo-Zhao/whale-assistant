import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { chartPath, csv, derive, historyPath, legacy, readCsv, snapshot, upsert } from './stats-history.mjs'
import { render } from './stats-svg.mjs'

const repo = 'Kotabo-Zhao/whale-assistant'
const history = readCsv(readFileSync(historyPath, 'utf8'), repo)
const sample = (date, downloads, time = '12:00') => ({
  date, downloads, stars: 0, apk: downloads, captured: `${date}T${time}:00.000Z`,
  source: `https://api.github.com/repos/${repo}/releases`,
})

test('verified baseline is preserved as the archive grows', () => {
  const initial = derive(history.filter(r => r.date <= '2026-12-27'))
  assert.equal(initial.length, 21)
  assert.deepEqual(initial.map(r => r.downloads), [
    116, 120, 239, 268, 275, 289, 293, 297, 306, 309, 315, 322, 327, 331, 368, 375, 409, 433, 441, 449, 484,
  ])
  assert.equal(initial[0].daily, null)
  assert.equal(initial.at(-1).daily, 35)
  assert.equal(initial.at(-1).apk, null)
  assert.match(initial.at(-1).source, /5ea8079ebec27572566037195d52ea9c1c7a8cb0/)
  assert.equal(initial.slice(1).reduce((n, r) => n + r.daily, 0), 368)
})

test('calendar gaps, counter drops, genuine zeros and year boundaries', () => {
  const rows = [sample('2024-12-31', 3), sample('2025-01-01', 3), sample('2025-01-04', 8),
    sample('2025-01-05', 6), sample('2025-01-06', 7)]
  assert.deepEqual(derive(rows).map(r => [r.daily, r.days, r.net]), [
    [null, null, null], [0, 1, 0], [null, 3, 5], [null, 1, -2], [1, 1, 1],
  ])
  const svg = render(rows, repo)
  assert.match(svg, /↓/)
  assert.doesNotMatch(svg, /2025-01-02|NaN|Infinity/)
  assert.equal(svg.match(/stroke-width="3"/g).length, 3)
  assert.deepEqual(readCsv(csv(rows), repo), rows)
})

test('unchanged runs are idempotent, changed runs replace and recompute', () => {
  const rows = [sample('2024-02-28', 5), sample('2024-02-29', 8)]
  assert.equal(upsert(rows, sample('2024-02-29', 8, '13:00')), rows)
  const changed = upsert(rows, sample('2024-02-29', 7, '13:00'))
  assert.equal(changed.length, 2)
  assert.equal(derive(changed).at(-1).daily, 2)
  assert.equal(upsert(changed, sample('2024-03-01', 7)).length, 3)
  assert.throws(() => upsert(rows, sample('2024-02-29', 9, '11:59')), /Stale/)
  assert.throws(() => upsert(rows, rows[0]), /Stale/)
})

test('reject broken counters, dates, foreign sources and altered daily deltas', () => {
  const row = sample('2024-01-01', 5)
  assert.throws(() => csv([row, row]))
  for (const bad of [{ date: '2024-02-31' }, { downloads: -4 }, { source: 'bad' }, { apk: 8 }])
    assert.throws(() => readCsv(csv([{ ...row, ...bad }]), repo))
  assert.throws(() => readCsv(csv(history), 'another/project'))
  assert.throws(() => readCsv(csv(history).replace(',484,35,', ',484,36,'), repo))
})

test('SVG has one visible point for an empty count and keeps only the latest 60 days', () => {
  const row = sample('2023-02-01', 0)
  const svg = render([row], repo)
  assert.doesNotMatch(svg, /NaN|Infinity/)
  assert.match(svg, /<circle/)
  assert.match(svg, /APK 每日新增 —/)
  assert.doesNotMatch(render([row, ...history], repo), /2023-02-01/)
})

const mock = (releases, assets = []) => async url => {
  const body = url.includes('/assets?') ? assets : url.includes('/releases?')
    ? releases[Number(new URL(url).searchParams.get('page')) - 1] ?? []
    : { full_name: repo, stargazers_count: 2 }
  return { ok: true, json: async () => body }
}
const release = { id: 101, draft: false, published_at: '2021-01-01T00:00:00Z', prerelease: true,
  assets: [{ id: 1, name: 'lite.APK', download_count: 4 }, { id: 2, name: 'SHA256SUMS.txt', download_count: 3 }] }

test('paginate, include published prereleases, skip drafts, separate APKs and use capture date', async () => {
  const first = Array.from({ length: 100 }, (_, i) => ({ ...release, id: i + 1, draft: true }))
  const next = [release, { ...release, id: 102, published_at: null }]
  const row = await snapshot(repo, 'test', mock([first, next]))
  assert.equal(row.downloads, 7)
  assert.equal(row.apk, 4)
  assert.equal(row.stars, 2)
  assert.equal(row.date, row.captured.slice(0, 10))
  assert.notEqual(row.date, release.published_at.slice(0, 10))
})

test('large attachment lists use the asset endpoint without double counting', async () => {
  const assets = Array.from({ length: 31 }, (_, i) => ({ id: 1000 + i, name: 'file.txt', download_count: 1 }))
  const row = await snapshot(repo, 'test', mock([[{ ...release, assets: assets.slice(0, 30) }]], assets))
  assert.equal(row.downloads, 31)
  assert.equal(row.apk, 0)
})

test('HTTP failure, pagination duplicates and missing data abort', async () => {
  await assert.rejects(snapshot(repo, 'test', async () => ({ ok: false, status: 403 })), /403/)
  await assert.rejects(snapshot(repo, 'test', mock([[release, release]])), /duplicate/)
  await assert.rejects(snapshot(repo, 'test', mock([[{ ...release, assets: [{ id: 9, name: 'a.apk' }] }]])))
})

test('recover from Git, exclude inherited charts, verify sources and rerun offline', t => {
  const dir = mkdtempSync(join(tmpdir(), 'whale-stats-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const run = (cmd, ...args) => execFileSync(cmd, args, { cwd: dir, encoding: 'utf8', stdio: 'pipe' })
  const cli = (...args) => run(process.execPath, join(import.meta.dirname, 'star-download-chart.mjs'), ...args)
  const git = (...args) => run('git', ...args)
  git('init', '-q')
  mkdirSync(join(dir, 'docs/images'), { recursive: true })
  const chart = join(dir, chartPath)
  const file = join(dir, historyPath)
  const old = (name, n) => `<svg aria-label="星标数与下载量累计折线图：星标 1、下载 ${n}（数据抓取于 2024-01-02）">
    <title>星标与下载量累计（${name}）</title>
    <text class="metric">1</text><text class="metric">${n}</text><text>抓取于 2024-01-02</text></svg>`
  assert.throws(() => legacy(old(repo, 5).replace('>5<', '>6<'), repo, 'a'.repeat(40)))
  for (const svg of [old('another/project', '1,234'), old(repo, '1,000'), old(repo, '1,003')]) {
    writeFileSync(chart, svg)
    git('add', chartPath)
    git('-c', 'user.name=Test', '-c', 'user.email=test@example.org', 'commit', '-qm', 'fixture')
  }
  cli('--recover')
  const data = readFileSync(file, 'utf8')
  assert.deepEqual(readCsv(data, repo).map(r => r.downloads), [1003])
  const svg = readFileSync(chart, 'utf8')
  cli('--offline')
  cli('--verify')
  cli('--recover')
  assert.equal(readFileSync(file, 'utf8'), data)
  assert.equal(readFileSync(chart, 'utf8'), svg)
  writeFileSync(file, data.replace(',1003,', ',1005,'))
  assert.throws(() => cli('--verify'), /Source mismatch/)
})

test('APK series starts at the first measured value, never at old attachment totals', () => {
  const before = history.find(r => r.date === '2026-12-27')
  const first = { ...sample('2026-12-28', 492), apk: 268 }
  const rows = [before, first]
  assert.equal(derive(rows)[1].apkDaily, null)
  assert.equal(derive(rows)[1].apkNet, null)
  const svg = render(rows, repo)
  assert.match(svg, /APK 累计下载 268 · APK 每日新增 —/)
  assert.doesNotMatch(svg, /484|492|NaN/)
  const later = upsert(rows, { ...first, apk: 269, captured: '2026-12-28T17:00:00.000Z' })
  assert.equal(derive(later).at(-1).apkDaily, null)
})

test('APK-only changes, real zeros, missing days and counter resets are independent of other assets', () => {
  const rows = [
    { ...sample('2024-12-30', 200), apk: 40 },
    { ...sample('2024-12-31', 215), apk: 40 },
    { ...sample('2025-01-01', 214), apk: 42 },
    { ...sample('2025-01-03', 240), apk: 45 },
    { ...sample('2025-01-04', 250), apk: 43 },
  ]
  assert.deepEqual(derive(rows).map(r => [r.apkDaily, r.apkNet]),
    [[null, null], [0, 0], [2, 2], [null, 3], [null, -2]])
  assert.match(render(rows.slice(0, 3), repo), /APK 累计下载 42 · APK 每日新增 \+2/)
  assert.match(render(rows, repo), /↓/)
  assert.deepEqual(readCsv(csv(rows), repo), rows)
  assert.throws(() => readCsv(csv(rows).replace(',2,2\n', ',5,2\n'), repo), /inconsistent/)
})

test('old CSV migrates without modifying original fields or losing source URLs', () => {
  const old = csv(history).trimEnd().split('\n').map(line => line.split(',').slice(0, 9).join(',')).join('\n') + '\n'
  assert.deepEqual(readCsv(old, repo), history)
  assert.equal(csv(readCsv(old, repo)), csv(history))
})

test('emulator consumes the workflow artifact without downloading a Release asset', () => {
  const yaml = readFileSync('.github/workflows/daily-release.yml', 'utf8')
  assert.doesNotMatch(yaml, /gh\s+release\s+download|\/releases\/download\//)
  assert.match(yaml, /actions\/upload-artifact@/)
  assert.match(yaml, /actions\/download-artifact@/)
  assert.equal(yaml.match(/name: smoke-apk\b/g)?.length, 2)
  assert.match(yaml, /sha256sum --check --strict SHA256SUMS\.txt/)
})
