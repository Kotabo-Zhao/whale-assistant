import { describe, expect, it } from 'vitest'
import { matchQuickTaskIntent } from './WhaleTaskIntent'

describe('matchQuickTaskIntent', () => {
  it('matches natural quick status queries', () => {
    expect(matchQuickTaskIntent('手机还剩多少电？')).toEqual({
      mode: 'quick',
      scope: 'status',
      command: '/execute Daily ~quick:battery',
    })
    expect(matchQuickTaskIntent('帮我看看电量和音量')).toEqual({
      mode: 'quick',
      scope: 'status',
      command: '/execute Daily ~quick:status',
    })
    expect(matchQuickTaskIntent('帮我做个设备体检')).toEqual({
      mode: 'quick',
      scope: 'status',
      command: '/execute Daily ~quick:status',
    })
  })

  it('matches natural quick settings queries', () => {
    expect(matchQuickTaskIntent('看看鲸鱼现在用的主题和语言')).toEqual({
      mode: 'quick',
      scope: 'settings',
      command: '/execute Daily ~quick:settings',
    })
    expect(matchQuickTaskIntent('查一下应用设置')).toEqual({
      mode: 'quick',
      scope: 'settings',
      command: '/execute Daily ~quick:settings',
    })
  })

  it('matches natural quick both and report requests', () => {
    expect(matchQuickTaskIntent('帮我检查电量和应用设置')).toEqual({
      mode: 'quick',
      scope: 'both',
      command: '/execute Daily ~quick:both',
    })
    expect(matchQuickTaskIntent('帮我检查电量和应用设置，生成报告')).toEqual({
      mode: 'report',
      scope: 'both',
      command: '/execute Daily ~report:both',
    })
    expect(matchQuickTaskIntent('帮我做个设备体检并生成报告')).toEqual({
      mode: 'report',
      scope: 'status',
      command: '/execute Daily ~report:status',
    })
    expect(matchQuickTaskIntent('看看鲸鱼现在用的主题和语言，生成报告')).toEqual({
      mode: 'report',
      scope: 'settings',
      command: '/execute Daily ~report:settings',
    })
  })

  it('matches compositional spoken status, settings, and report phrases', () => {
    expect(matchQuickTaskIntent('现在手机电量还有多少？')).toEqual({
      mode: 'quick',
      scope: 'status',
      command: '/execute Daily ~quick:battery',
    })
    expect(matchQuickTaskIntent('帮我查查手机电量')).toEqual({
      mode: 'quick',
      scope: 'status',
      command: '/execute Daily ~quick:battery',
    })
    expect(matchQuickTaskIntent('我手机还有多少电')).toEqual({
      mode: 'quick',
      scope: 'status',
      command: '/execute Daily ~quick:battery',
    })
    expect(matchQuickTaskIntent('查一下现在的媒体音量')).toEqual({
      mode: 'quick',
      scope: 'status',
      command: '/execute Daily ~quick:volume',
    })
    expect(matchQuickTaskIntent('查下电量和应用主题')).toEqual({
      mode: 'quick',
      scope: 'both',
      command: '/execute Daily ~quick:both',
    })
    expect(matchQuickTaskIntent('帮我看看手机电量和应用设置，生成一份报告')).toEqual({
      mode: 'report',
      scope: 'both',
      command: '/execute Daily ~report:both',
    })
  })

  it('does not over-match unrelated words or mixed unsupported targets', () => {
    for (const phrase of [
      '查下电量和天气',
      '今天聊什么主题',
      '这是什么语言',
      '帮我看看系统设置',
      '手机电量掉得快怎么办',
    ]) {
      expect(matchQuickTaskIntent(phrase), phrase).toBeNull()
    }
  })

  it('rejects negations, hypotheticals, teaching, quotes, multi-line, slash commands, and unsupported actions', () => {
    const negatives = [
      '不要查电量',
      '别做设备体检',
      '如果手机还剩多少电会关机',
      '假设我想查电量',
      '怎么查看手机还剩多少电？',
      '教我怎么看主题和语言',
      '“帮我看看电量和音量”是什么意思',
      '帮我看看电量\n顺便写首诗',
      '帮我看看电量，然后打开时钟',
      '帮我调高音量',
      '把主题改成深色',
      '帮我查一下电量并发给小王',
      '/execute Daily 检查电量',
      '／pin Daily k=v',
      '设备体检报告一般怎么写',
    ]
    for (const phrase of negatives) {
      expect(matchQuickTaskIntent(phrase), phrase).toBeNull()
    }
  })
})