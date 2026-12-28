// 运行方式及快照口径见 docs/STATS.md。离线操作不需要 GitHub 凭据。
import { execFileSync } from 'node:child_process'
import { mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { parseArgs } from 'node:util'
import { chartPath, csv, derive, historyPath, readCsv, recover, snapshot, upsert, verify } from './stats-history.mjs'
import { render } from './stats-svg.mjs'

const { values } = parseArgs({ options: {
  repo: { type: 'string', default: 'Kotabo-Zhao/whale-assistant' },
  out: { type: 'string', default: chartPath },
  history: { type: 'string', default: historyPath },
  offline: { type: 'boolean' },
  recover: { type: 'boolean' },
  verify: { type: 'boolean' },
} })
const { repo, offline } = values
const out = resolve(values.out)
const history = resolve(values.history)
if (!/^[\w.-]+\/[\w.-]+$/.test(repo) || repo.split('/').some(s => /^\.+$/.test(s)))
  throw new Error('Expected owner/repository')
if (history === out) throw new Error('Output and history must differ')
if ([offline, values.recover, values.verify].filter(Boolean).length > 1)
  throw new Error('Choose only one offline mode')

function token() {
  if (process.env.GITHUB_TOKEN) return process.env.GITHUB_TOKEN
  try {
    return execFileSync('gh', ['auth', 'token'], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
  } catch {
    throw new Error('Set GITHUB_TOKEN or log in with gh')
  }
}

async function save(path, data) {
  await mkdir(dirname(path), { recursive: true })
  const tmp = path + '.' + process.pid + '.tmp'
  try {
    await writeFile(tmp, data, { flag: 'wx' })
    await rename(tmp, path)
  } finally {
    await rm(tmp, { force: true })
  }
}

let rows
try {
  rows = readCsv(await readFile(history, 'utf8'), repo)
} catch (error) {
  if (error.code !== 'ENOENT' || offline || values.verify) throw error
  if (!values.recover && history === resolve(historyPath))
    throw new Error('Missing tracked CSV. Restore it or use --recover with full Git history.')
  rows = []
}
if (values.recover) rows = recover(rows, repo)
else if (values.verify) verify(rows, repo)
else if (!offline) rows = upsert(rows, await snapshot(repo, token()))

const svg = render(rows, repo)
if (values.verify) {
  if ((await readFile(out, 'utf8')).replaceAll('\r\n', '\n') !== svg) throw new Error('Stale SVG')
} else {
  if (!offline) await save(history, csv(rows))
  await save(out, svg)
}
const latest = derive(rows).at(-1)
if (latest.apkNet < 0) console.warn('APK 计数回落，请检查是否有安装包被删除或替换。')
console.log(JSON.stringify({ repo, snapshots: rows.length, ...latest }, null, 2))
