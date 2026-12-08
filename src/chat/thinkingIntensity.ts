/**
 * 用户可选的思考强度。取值与 DeepSeek `reasoning_effort` 的真实档位一一对应。
 *
 * 官方没有单独的「中」：`medium` 会被接口折叠成 `high`。
 * 不传该字段时官方默认就是 `high`，所以这里的缺省也是 `high`，现有对话不会变。
 */

export const THINKING_EFFORT_STORAGE_KEY = 'whale.thinkingEffort.v1'

export const THINKING_EFFORTS = ['none', 'low', 'high', 'max'] as const

export type ThinkingEffort = (typeof THINKING_EFFORTS)[number]

export const DEFAULT_THINKING_EFFORT: ThinkingEffort = 'high'

export function parseThinkingEffort(raw: unknown): ThinkingEffort | null {
  if (typeof raw !== 'string') return null
  const value = raw.trim().toLowerCase()
  if (value === 'none' || value === 'off' || value === 'disabled') return 'none'
  if (value === 'minimal' || value === 'low') return 'low'
  if (value === 'medium' || value === 'high' || value === 'xhigh') return 'high'
  if (value === 'max' || value === 'ultra') return 'max'
  return null
}

/** 用户真正存过的档位。没存过是 null，不能把它和「默认的高」混成一次写入。 */
export function explicitThinkingEffort(): ThinkingEffort | null {
  try {
    return parseThinkingEffort(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY))
  } catch {
    return null
  }
}

export function readThinkingEffort(): ThinkingEffort {
  return explicitThinkingEffort() ?? DEFAULT_THINKING_EFFORT
}

/** 只接受真实档位（含官方别名）。写不进去时返回 null，不改已有记录。 */
export function saveThinkingEffort(raw: string): ThinkingEffort | null {
  const effort = parseThinkingEffort(raw)
  if (!effort) return null
  try {
    window.localStorage.setItem(THINKING_EFFORT_STORAGE_KEY, effort)
  } catch {
    return null
  }
  return effort
}
