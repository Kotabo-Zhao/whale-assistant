import { mkdtemp, rm, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { tmpdir } from 'node:os'
import { spawnSync } from 'node:child_process'
import { test } from 'node:test'
import assert from 'node:assert/strict'

import { defaultTargets, readJson, validateManifest } from './validate-manifests.mjs'

const appRoot = resolve(import.meta.dirname, '..')
const validator = resolve(appRoot, 'scripts/validate-manifests.mjs')

function assertReports(errors, pattern, hint) {
  assert.ok(errors.length > 0, `期望校验失败，实际全部通过（${hint}）`)
  for (const error of errors) {
    assert.match(error, /[\u4e00-\u9fa5]/, `报错必须是中文：${error}`)
  }
  assert.ok(
    errors.some(error => pattern.test(error)),
    `期望出现匹配 ${pattern} 的报错，实际是：\n${errors.join('\n')}`,
  )
}

function runCli(args) {
  return spawnSync(process.execPath, [validator, ...args], {
    cwd: appRoot,
    encoding: 'utf8',
    timeout: 60_000,
    windowsHide: true,
  })
}

test('校验器自检：schema 里出现不受支持的关键字必须报错，而不是静默忽略', () => {
  const errors = validateManifest({ a: 1 }, { type: 'object', allOf: [{ required: ['b'] }] })
  assertReports(errors, /^\[schema\] \$：不支持的关键字 "allOf"/, 'schema 用了校验器不支持的关键字')
})

test('校验器自检：同一份 schema 对合法样本通过、对被改坏的样本报错', () => {
  const schema = {
    type: 'object',
    required: ['name'],
    additionalProperties: false,
    properties: { name: { type: 'string', minLength: 1 } },
  }
  assert.deepEqual(validateManifest({ name: 'whale' }, schema), [])
  assertReports(
    validateManifest({ name: '' }, schema),
    /最小长度/,
    '空名字必须报错',
  )
  assertReports(
    validateManifest({ name: 'whale', extra: true }, schema),
    /未声明的字段/,
    '多余字段必须报错',
  )
})

test('校验器自检：解析失败要给出中文原因', () => {
  assert.throws(
    () => readJson(resolve(appRoot, 'README.md')),
    error => /不是合法 JSON/.test(error.message) && /[\u4e00-\u9fa5]/.test(error.message),
  )
  assert.throws(
    () => readJson(resolve(appRoot, 'scripts/fixtures/不存在.json')),
    error => /读不到文件/.test(error.message),
  )
})

test('默认清单表为空：容器运行时清单已不在仓库里', () => {
  assert.deepEqual(defaultTargets(), [])
})

test('无参数运行时说明没有受管清单，而不是假装校验通过了一批文件', () => {
  const result = runCli([])
  assert.equal(result.status, 0, result.stderr)
  assert.match(result.stdout, /没有受管清单/)
})

test('只给 --file 不给 --schema 时失败', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'whale-manifest-'))
  try {
    const file = join(dir, 'sample.json')
    await writeFile(file, '{}\n')
    const result = runCli(['--file', file])
    assert.equal(result.status, 2)
    assert.match(result.stderr, /成对/)
  } finally {
    await rm(dir, { recursive: true, force: true })
  }
})
