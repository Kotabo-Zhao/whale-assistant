#!/usr/bin/env node
import { spawnSync } from 'node:child_process'

console.log('=== Whale Assistant: Quality Gate Check ===\n')
let hasError = false

function runStep(index, name, cmd, args) {
  process.stdout.write(`[${index}/3] Running ${name}... `)
  const res = spawnSync(cmd, args, { stdio: 'pipe', encoding: 'utf-8' })
  if (res.status === 0) {
    console.log('PASS')
  } else {
    console.log('FAIL')
    if (res.stdout) console.log(res.stdout)
    if (res.stderr) console.error(res.stderr)
    hasError = true
  }
}

// 1. Validate manifests against schemas
runStep(1, 'Manifest schema validation', 'node', ['scripts/validate-manifests.mjs'])

// 2. Android resources check
const pyCmd = process.platform === 'win32' ? 'python' : 'python3'
runStep(2, 'Android resources integrity', pyCmd, ['scripts/check-android-resources.py'])

// 3. Git diff whitespace check
// CI 的 gates 作业对「本次推送区间」跑 `git diff --check`，命中就以非零退出；本地这条必须以
// 同样的口径失败，否则本地绿灯推上去照样红，门禁就变成了安慰剂。本地只能看工作区到 HEAD 的
// 区间，这一点在输出里说明，避免误以为和 CI 完全等价。
process.stdout.write('[3/3] Checking whitespace and conflict markers... ')
const diffCheck = spawnSync('git', ['diff', '--check', 'HEAD'], {
  encoding: 'utf-8',
})
if (diffCheck.status === 0) {
  console.log('PASS')
} else {
  console.log('FAIL (工作区存在行尾空白 / 冲突标记 / 多余空行；CI 对推送区间同样硬失败)')
  if (diffCheck.stdout) console.log(diffCheck.stdout)
  hasError = true
}

console.log('')
if (hasError) {
  console.error('Gate check failed! Please address the errors above before pushing.')
  process.exit(1)
} else {
  console.log('All gate checks passed!')
}
