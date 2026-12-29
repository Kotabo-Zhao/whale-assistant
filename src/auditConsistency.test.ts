import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

const root = resolve(import.meta.dirname, '..')
const read = (path: string) => readFileSync(resolve(root, path), 'utf8')

function schemaNames(source: string): Set<string> {
  return new Set([...source.matchAll(/\bschema\(\s*"([^"]+)"/g)].map(match => match[1]))
}

function mutatingLiterals(source: string): string[] {
  const start = source.indexOf('name in setOf(')
  const slice = source.slice(start)
  const end = slice.indexOf('\n    )')
  expect(start).toBeGreaterThan(0)
  expect(end).toBeGreaterThan(0)
  return [...slice.slice(0, end).matchAll(/"([^"]+)"/g)].map(match => match[1])
}

/** when 分支里只要出现可能为真的 mutating 标记，调度器的 isMutating 名单就必须包含该工具。 */
function branchesThatCanMutate(source: string): string[] {
  const execute = source.slice(0, source.indexOf('} catch (error: Throwable)'))
  const parts = execute.split(/\n {16}"([^"]+)" ->/)
  const names: string[] = []
  for (let index = 1; index < parts.length; index += 2) {
    const name = parts[index]
    const body = parts[index + 1] ?? ''
    const flags = [...body.matchAll(/mutating\s*=\s*([^,\n)]+)/g)].map(match => match[1].trim())
    if (flags.some(flag => flag !== 'false')) names.push(name)
  }
  return names
}

describe('audit recount stays tied to the registry', () => {
  const registry = read('android/app/src/main/java/io/deepseekharness/mobile/companion/WhaleNativeToolRegistry.kt')
  const plugin = read('android/app/src/main/java/io/deepseekharness/mobile/MobileRuntimePlugin.kt')
  const readme = read('README.md')
  const architecture = read('docs/ARCHITECTURE.md')
  const androidReadme = read('android/README.md')
  const names = schemaNames(registry)
  const pluginMethods = plugin.match(/@PluginMethod\b/g)?.length ?? 0

  it('documents the schema() and @PluginMethod counts that the code actually has', () => {
    expect(names.size).toBeGreaterThan(0)
    expect(pluginMethods).toBeGreaterThan(0)
    for (const doc of [readme, architecture]) {
      expect(doc).toContain(`${names.size} 项进程内原生工具`)
    }
    expect(readme).toContain(`${pluginMethods} 个 Bridge 方法`)
    expect(architecture).toContain(`${pluginMethods} 个`)
    expect(architecture).toContain('@PluginMethod')
    expect(androidReadme).toContain(`${pluginMethods} 个`)
    expect(androidReadme).toContain('@PluginMethod')
    expect(registry).toContain(`共注册 ${names.size} 项进程内原生工具`)
  })

  it('keeps isMutating aligned with schema names and ToolOutcome write flags', () => {
    const literals = mutatingLiterals(registry)
    const executable = new Set([...registry.matchAll(/\n {16}"([^"]+)" ->/g)].map(match => match[1]))
    expect(new Set(literals).size).toBe(literals.length)
    for (const name of literals) {
      const known = names.has(name) || executable.has(name)
      expect(known, `${name} is in isMutating but is neither a schema() nor an execute branch`).toBe(true)
    }
    const covered = new Set(literals)
    for (const name of branchesThatCanMutate(registry)) {
      const allowed = covered.has(name) || name.startsWith('custom_') || name.startsWith('mcp__') || name === 'whale_call'
      expect(allowed, `${name} can mutate but isMutating does not list it`).toBe(true)
    }
  })
})

describe('audit copy matches the code', () => {
  it('does not describe on-device BGE in companion settings', () => {
    const activity = read('android/app/src/main/java/io/deepseekharness/mobile/companion/CompanionActivity.kt')
    expect(activity).not.toContain('本地语义检索')
    expect(activity).not.toContain('在本机运行')
    expect(activity).toContain('云端语义检索')
    expect(activity).toContain('配置云端向量接口')
  })

  it('points the stats chart at this repository', () => {
    const script = read('scripts/star-download-chart.mjs')
    const workflow = read('.github/workflows/stats-chart.yml')
    expect(script).toMatch(/repo:\s*\{\s*type:\s*'string',\s*default:\s*'Kotabo-Zhao\/whale-assistant'\s*\}/)
    expect(script).not.toContain('deepseek-phone-agent')
    expect(workflow).toContain('--repo "$GITHUB_REPOSITORY"')
    expect(workflow).toContain("github.repository == 'Kotabo-Zhao/whale-assistant'")
    expect(workflow).toContain('github.event.workflow_run.head_repository.full_name == github.repository')
  })

  it('runs vitest in the daily Lite release and leaves the heavy script suite out', () => {
    const workflow = read('.github/workflows/daily-release.yml')
    expect(workflow).toContain('pnpm test')
    expect(workflow).not.toMatch(/^\s*pnpm run test:scripts/m)
    expect(workflow).toContain('testDebugUnitTest')
    expect(workflow).toContain('assembleDebug')
    expect(workflow).not.toContain('whaleSeparateRuntime')
  })

  it('keeps the version badge, license line, and gitleaks title on Whale Assistant', () => {
    const version = read('android/app/build.gradle').match(/versionName\s+'([^']+)'/)?.[1]
    expect(version).toBeTruthy()
    expect(JSON.parse(read('package.json'))).toMatchObject({ version })
    expect(read('docs/RELEASE_CHECKLIST.md')).toContain(version!)
    expect(read('README.md')).toContain('Version-' + version!.replaceAll('-', '--'))
    expect(read('android/README.md')).toContain(version!)
    expect(read('docs/ARCHITECTURE.md')).toContain(version!)
    expect(read('LICENSE')).toContain('Copyright (c) 2026 Whale Assistant contributors')
    expect(read('LICENSE')).not.toContain('DeepSeek Harness Mobile contributors')
    expect(read('.gitleaks.toml')).toContain('title = "Whale Assistant"')
  })

  it('keeps daily and local upgrades above the shipped 1.0.0 APK across branches', () => {
    const gradle = read('android/app/build.gradle')
    const workflow = read('.github/workflows/daily-release.yml')
    const baseline = Number(gradle.match(/def baselineCode = (\d+)/)?.[1])
    expect(baseline).toBeGreaterThan(10250)
    expect(gradle).toContain('requestedCode < baselineCode')
    expect(workflow).toContain('VERSION_CODE=$((10000 + GITHUB_RUN_NUMBER))')
    expect(workflow).toContain('-PwhaleVersionCode="$VERSION_CODE"')
    expect(workflow).toContain("versionCode='$VERSION_CODE' versionName='$VERSION_NAME'")
  })

  it('documents why cleartext stays on and names the four interface styles', () => {
    const manifest = read('android/app/src/main/AndroidManifest.xml')
    expect(manifest).toContain('usesCleartextTraffic="true"')
    expect(manifest).toContain('DeviceBridge')
    expect(manifest).toContain('MANAGE_EXTERNAL_STORAGE')
    expect(manifest).toContain('REQUEST_INSTALL_PACKAGES')
    const architecture = read('docs/ARCHITECTURE.md')
    for (const style of ['simple', 'cute', 'phantom', 'pixel']) {
      expect(architecture).toContain(style)
    }
    expect(architecture).not.toContain('三主题 Quiet Luxury')
  })
})
