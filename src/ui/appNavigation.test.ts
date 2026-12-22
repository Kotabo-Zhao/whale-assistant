import { describe, expect, it } from 'vitest'
import { appViews, hasMainTabs, needsDeviceStatus, primaryDestination, type AppView } from './appNavigation'

describe('主导航归属', () => {
  it('对话、工作台、工坊、我的各有一个归属，详情不堆叠另一套底栏', () => {
    expect(new Set(appViews.map(primaryDestination))).toEqual(new Set(['whale-chat', 'assistant-tasks', 'tools', 'settings']))
    expect(appViews.filter(hasMainTabs).sort()).toEqual(['assistant-tasks', 'settings', 'tools', 'whale-chat'])
    expect(primaryDestination('whale-chat')).toBe('whale-chat')
    expect(primaryDestination('plugins')).toBe('tools')
    expect(primaryDestination('sessions')).toBe('whale-chat')
    expect(primaryDestination('assistant-tasks')).toBe('assistant-tasks')
    expect(primaryDestination('reminders')).toBe('settings')
  })
  it.each<AppView>(['settings', 'settings-models', 'settings-runtime-keepalive', 'settings-diagnostics-log',
    'environment', 'versions', 'files', 'assistant-memory', 'assistant-persona'])('%s 归到我的', view => {
    expect(primaryDestination(view)).toBe('settings')
  })
  it('普通页面不主动轮询设备状态', () => {
    expect(appViews.filter(hasMainTabs).some(needsDeviceStatus)).toBe(false)
    expect(needsDeviceStatus('settings')).toBe(false)
    expect(needsDeviceStatus('settings-advanced')).toBe(true)
  })
})
