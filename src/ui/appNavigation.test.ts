import { describe, expect, it } from 'vitest'
import { appViews, hasMainTabs, needsDeviceStatus, primaryDestination, type AppView } from './appNavigation'

describe('主导航归属', () => {
  it('小鲸、安排、我的各有一个归属，详情不堆叠另一套底栏', () => {
    expect(new Set(appViews.map(primaryDestination))).toEqual(new Set(['whale-chat', 'agenda', 'me']))
    expect(appViews.filter(hasMainTabs).sort()).toEqual(['agenda', 'me', 'whale-chat'])
    expect(primaryDestination('whale-chat')).toBe('whale-chat')
    expect(primaryDestination('sessions')).toBe('whale-chat')
    expect(primaryDestination('assistant-tasks')).toBe('agenda')
    expect(primaryDestination('reminders')).toBe('me')
  })
  it.each<AppView>(['settings', 'settings-models', 'settings-runtime-keepalive', 'settings-diagnostics-log',
    'environment', 'versions', 'files', 'plugins', 'tools', 'assistant-memory', 'assistant-persona'])('%s 归到我的', view => {
    expect(primaryDestination(view)).toBe('me')
  })
  it('普通页面不主动轮询设备状态', () => {
    expect(appViews.filter(hasMainTabs).some(needsDeviceStatus)).toBe(false)
    expect(needsDeviceStatus('settings')).toBe(false)
    expect(needsDeviceStatus('settings-advanced')).toBe(true)
  })
})
