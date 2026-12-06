#!/usr/bin/env node
import { spawnSync } from 'node:child_process'
import { readFileSync, existsSync } from 'node:fs'
import { resolve } from 'node:path'

console.log('=== Whale Assistant: Quality Gate Check ===\n')
let hasError = false

function runStep(index, name, cmd, args) {
  process.stdout.write(`[${index}/4] Running ${name}... `)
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

// 3. Submodule pin check
// 每日 Lite Release 不初始化 harness-web。pin 必须和已提交的 gitlink 一致，
// 这件事不需要把子模块拉下来。工作区如果已经初始化，HEAD 也必须等于 pin。
process.stdout.write('[3/4] Checking harness-web pin consistency... ')
try {
  const pinPath = resolve('harness-web.pin')
  if (existsSync(pinPath)) {
    const pinSha = readFileSync(pinPath, 'utf8')
      .split('\n')
      .map(line => line.trim())
      .filter(line => line && !line.startsWith('#'))[0]

    const lsTree = spawnSync('git', ['ls-tree', 'HEAD', 'harness-web'], { encoding: 'utf-8' })
    const gitlink = ((lsTree.stdout || '').match(/^160000 commit ([0-9a-f]{40})\t/m) || [])[1] || ''
    // 空目录不是 git 仓库时，`git -C harness-web` 会往上走到父仓库，rev-parse 得到的是本仓库 HEAD。
    // 只有 toplevel 正好是 harness-web 才算子模块已经初始化。
    const top = spawnSync('git', ['-C', 'harness-web', 'rev-parse', '--show-toplevel'], { encoding: 'utf-8' })
    const initialized = top.status === 0 && resolve((top.stdout || '').trim()) === resolve('harness-web')
    const worktree = initialized
      ? spawnSync('git', ['-C', 'harness-web', 'rev-parse', 'HEAD'], { encoding: 'utf-8' })
      : { stdout: '' }
    const actualSha = worktree.stdout ? worktree.stdout.trim() : ''

    if (!pinSha || !/^[0-9a-f]{40}$/.test(pinSha)) {
      console.log('FAIL')
      console.error('harness-web.pin 存在，但里面没有可用的 40 位 pin')
      hasError = true
    } else if (!gitlink) {
      console.log('FAIL')
      console.error('HEAD 上没有 harness-web gitlink，pin 无法对上已提交的子模块版本')
      hasError = true
    } else if (pinSha !== gitlink) {
      console.log('FAIL')
      console.error(`Submodule mismatch: harness-web.pin=${pinSha}, gitlink=${gitlink}`)
      hasError = true
    } else if (actualSha && actualSha !== pinSha) {
      console.log('FAIL')
      console.error(`Submodule mismatch: harness-web.pin=${pinSha}, worktree HEAD=${actualSha}`)
      hasError = true
    } else if (!actualSha) {
      console.log('PASS (pin matches gitlink; worktree not initialized, Lite daily release does not init it)')
    } else {
      console.log('PASS')
    }
  } else {
    console.log('SKIP (no pin file)')
  }
} catch (e) {
  console.log('FAIL')
  console.error(`子模块 pin 检查无法完成：${e.message}`)
  hasError = true
}

// 4. Git diff whitespace check
// CI 的 gates 作业对「本次推送区间」跑 `git diff --check`，命中就以非零退出；本地这条必须以
// 同样的口径失败，否则本地绿灯推上去照样红，门禁就变成了安慰剂。本地只能看工作区到 HEAD 的
// 区间，这一点在输出里说明，避免误以为和 CI 完全等价。
process.stdout.write('[4/4] Checking whitespace and conflict markers... ')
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
