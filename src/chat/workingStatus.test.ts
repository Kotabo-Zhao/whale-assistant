import { describe, expect, it } from 'vitest'
import {
  DEBUG_REASONING_STORAGE_KEY,
  WORK_PHRASES,
  debugReasoningEnabled,
  visibleApprovalSummary,
  visibleStepLabel,
  visibleWorkerStep,
  workStatusCategory,
  workStatusDetail,
  workStatusLabel,
} from './workingStatus'

const LEAKY = [
  '',
  'thinking',
  'reasoning',
  'thinking|理解你的问题并规划步骤',
  'analyzing|分析「whale_web_search」结果，决定下一步',
  'web|联网搜索「天气」',
  'web|抓取网页 example.com',
  '正在执行工具：whale_code_run',
  '{"tool":"whale_web_fetch","url":"https://example.com"}',
  'steering',
  'restarting',
  'cancelling',
  'synthesizing',
  'confirm|请确认是否执行 whale_share_text',
  'worker|并行执行 3 项：whale_web_search、whale_web_fetch',
  'step:执行 whale_phone_tap',
  '第 4 轮推理中…',
  '第 2 轮生成回复中…',
  'mcp__files_read',
]

describe('work status phrases', () => {
  it('maps engine phases and tool names onto one short line', () => {
    expect(workStatusLabel({ phase: 'thinking' })).toBe('正在想')
    expect(workStatusLabel({ phase: 'thinking|正在想' })).toBe('正在想')
    expect(workStatusLabel({ phase: 'web|正在读网页' })).toBe('正在读网页')
    expect(workStatusLabel({ phase: 'web|抓取网页 example.com' })).toBe('正在读网页')
    expect(workStatusLabel({ tool: 'whale_web_search' })).toBe('正在查资料')
    expect(workStatusLabel({ tool: 'whale_knowledge_read' })).toBe('正在查资料')
    expect(workStatusLabel({ tool: 'whale_memory_save' })).toBe('正在查资料')
    expect(workStatusLabel({ tool: 'whale_web_fetch' })).toBe('正在读网页')
    expect(workStatusLabel({ tool: 'whale_web_render' })).toBe('正在读网页')
    expect(workStatusLabel({ phase: 'synthesizing' })).toBe('正在整理结果')
    expect(workStatusLabel({ phase: 'analyzing|汇总当前进展' })).toBe('正在整理结果')
    expect(workStatusLabel({ phase: 'steering' })).toBe('正在调整')
    expect(workStatusLabel({ phase: 'cancelling' })).toBe('正在停下来')
    expect(workStatusLabel({ approvalPending: true, tool: 'whale_share_text' })).toBe('正在等你确认')
    expect(workStatusLabel({ tool: 'whale_code_run' })).toBe('正在写东西')
    expect(workStatusLabel({ tool: 'whale_phone_tap' })).toBe('正在看屏幕')
    expect(workStatusLabel({ tool: 'whale_worker_submit' })).toBe('正在安排后台')
  })

  it('never returns a raw tool name, JSON, or reasoning text', () => {
    for (const sample of LEAKY) {
      const label = workStatusLabel({ phase: sample, tool: sample.includes('whale_') ? '' : 'whale_web_search' })
      expect(WORK_PHRASES).toContain(label)
      expect(label).not.toMatch(/whale_|mcp__|\{|\}|推理过程|understanding/i)
    }
    expect(visibleStepLabel('执行 whale_web_search', 'whale_web_search')).toBe('正在查资料')
    expect(visibleStepLabel('查到三篇', 'whale_web_search')).toBe('查到三篇')
    expect(visibleApprovalSummary('请确认是否执行 whale_share_text：草稿')).toBe('请确认：草稿')
    expect(visibleApprovalSummary('请确认是否执行 whale_share_text：草稿')).not.toMatch(/whale_/)
    expect(visibleWorkerStep('正在执行工具：whale_knowledge_save')).toBe('正在查资料')
    expect(visibleWorkerStep('准备执行')).toBe('准备执行')
    expect(visibleWorkerStep('阶段 2 · 正在读网页')).toBe('阶段 2 · 正在读网页')
  })
})

describe('debug reasoning switch', () => {
  it('stays off unless the hidden key is exactly 1', () => {
    window.localStorage.removeItem(DEBUG_REASONING_STORAGE_KEY)
    expect(debugReasoningEnabled()).toBe(false)
    window.localStorage.setItem(DEBUG_REASONING_STORAGE_KEY, 'true')
    expect(debugReasoningEnabled()).toBe(false)
    window.localStorage.setItem(DEBUG_REASONING_STORAGE_KEY, '1')
    expect(debugReasoningEnabled()).toBe(true)
  })
})

describe('work status real-state detail & category', () => {
  it('extracts clean live context without leaking tool names or JSON', () => {
    expect(workStatusLabel({ phase: 'web|正在读网页 · github.com' })).toBe('正在读网页')
    expect(workStatusDetail({ phase: 'web|正在读网页 · github.com' })).toBe('github.com')
    expect(workStatusDetail({ phase: 'memory|正在查资料 · 「今天天气」' })).toBe('「今天天气」')
    expect(workStatusDetail({ phase: 'worker|正在整理结果 · 3 项并行' })).toBe('3 项并行')
    expect(workStatusDetail({ phase: 'web|正在读网页 · whale_web_fetch' })).toBe('')
    expect(workStatusDetail({ phase: 'synthesizing', stepCount: 3 })).toBe('已汇总 3 步结果')
    expect(workStatusCategory({ phase: 'file|正在写东西', phrase: '正在写东西' })).toBe('file')
  })
})
