export type PartyMemberRole = 'planner' | 'researcher' | 'operator' | 'verifier' | 'general'

export interface PartyMemberItem {
  id: string
  title: string
  status: string
  attention?: string
  step?: string
  role?: PartyMemberRole
  roleLabel?: string
  round?: number
  elapsedSec?: number
  handoffKey?: string
}

export function inferPartyRole(rawRole: unknown, title: string, step?: string): PartyMemberRole {
  const clean = typeof rawRole === 'string' ? rawRole.trim().toLowerCase() : ''
  if (clean === 'planner' || clean === 'researcher' || clean === 'operator' || clean === 'verifier' || clean === 'general') {
    return clean
  }
  const text = `${title} ${step ?? ''}`.toLowerCase()
  if (/规划|拆解|方案|架构|plan/.test(text)) return 'planner'
  if (/校验|验收|审计|复核|测试|verify|audit/.test(text)) return 'verifier'
  if (/调研|检索|搜索|查证|资料|网页|research/.test(text)) return 'researcher'
  if (/代码|脚本|实现|编写|控屏|生成|build|code/.test(text)) return 'operator'
  return 'general'
}
