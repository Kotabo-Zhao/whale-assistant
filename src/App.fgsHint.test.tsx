import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { beforeEachAppTest, bridge, keepAlive, openSettingsPage } from './__tests__/appTestHarness'
import { FGS_HINT_STORAGE_KEY } from './ui/fgsHint'

vi.mock('./platform/native', () => ({ runtimeBridge: bridge }))

import { App } from './App'

/**
 * 保存「后台保持」之后服务没起来：不再弹全屏的「前台服务被系统拦截」，
 * 只有系统真的拒绝了才在「后台」页里放一条可关的轻提示，且只说一次。
 */
async function toggleKeepAliveAndSave(): Promise<void> {
  fireEvent.click(await screen.findByRole('switch', { name: /后台保持 Harness/ }))
  fireEvent.click(screen.getByRole('button', { name: '返回设置' }))
  await waitFor(() => expect(bridge.saveSettings).toHaveBeenCalled(), { timeout: 5_000 })
  // 应用侧是 1.5 秒的真实复核定时器：等它跑完。
  await waitFor(() => expect(bridge.getKeepAliveState.mock.calls.length).toBeGreaterThan(2), { timeout: 5_000 })
  await new Promise(resolve => setTimeout(resolve, 1_700))
}

async function reopenRuntimePage(): Promise<void> {
  fireEvent.click(await screen.findByRole('button', { name: /后台/ }))
  await screen.findByRole('heading', { name: '后台' })
}

describe('前台服务被系统拒绝的提示', () => {
  beforeEach(() => {
    beforeEachAppTest()
    bridge.saveSettings.mockImplementation((value: Record<string, unknown>) => Promise.resolve({ ...value, keepRuntimeInBackground: true }))
  })
  afterEach(() => vi.restoreAllMocks())

  it('服务没运行但系统没有拒绝（Harness 没在跑）：不弹窗，也没有提示', async () => {
    bridge.getKeepAliveState.mockResolvedValue({ ...keepAlive, keepRuntimeInBackground: true, foregroundServiceActive: false, foregroundStartError: null })
    render(<App />)
    await openSettingsPage('后台')
    await toggleKeepAliveAndSave()
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryByText('前台服务被系统拦截')).toBeNull()
    await reopenRuntimePage()
    expect(screen.queryByTestId('fgs-hint')).toBeNull()
  }, 30_000)

  it('系统真的拒绝了：不弹模态，只在后台页出现一条轻提示，指引在一次点按之后', async () => {
    bridge.getKeepAliveState.mockResolvedValue({ ...keepAlive, keepRuntimeInBackground: true, foregroundServiceActive: false, foregroundStartError: 'start_disallowed' })
    render(<App />)
    await openSettingsPage('后台')
    await toggleKeepAliveAndSave()
    expect(screen.queryByRole('dialog')).toBeNull()
    await reopenRuntimePage()
    const hint = await screen.findByTestId('fgs-hint')
    expect(hint).toHaveTextContent('下次打开时会接着做')
    expect(screen.queryByRole('dialog')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '查看设置指引' }))
    expect(await screen.findByRole('dialog')).toHaveTextContent('前台服务被系统拦截')
  }, 30_000)

  it('点「不再提醒」后永久关掉，之后再被拒也不出现', async () => {
    bridge.getKeepAliveState.mockResolvedValue({ ...keepAlive, keepRuntimeInBackground: true, foregroundServiceActive: false, foregroundStartError: 'foreground_declined' })
    render(<App />)
    await openSettingsPage('后台')
    await toggleKeepAliveAndSave()
    await reopenRuntimePage()
    fireEvent.click(await screen.findByRole('button', { name: '不再提醒' }))
    expect(screen.queryByTestId('fgs-hint')).toBeNull()
    expect(JSON.parse(window.localStorage.getItem(FGS_HINT_STORAGE_KEY) ?? '{}') as { dismissed?: boolean }).toEqual(expect.objectContaining({ dismissed: true }))
  }, 30_000)
})
