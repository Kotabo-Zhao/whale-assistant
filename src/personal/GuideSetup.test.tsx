import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { GuideSetup } from './GuideSetup'

const ready = {
  status: 'ready', active: false, allowed: 2, ok: true, apps: [
    { packageName: 'example.reader', label: '阅读器' },
    { packageName: 'example.maps', label: '地图' },
  ],
}

describe('guide setup', () => {
  beforeEach(() => localStorage.clear())

  function setup() {
    const companionDashboard = vi.fn().mockResolvedValue(ready)
    const onClose = vi.fn()
    const bridge = { companionDashboard } as unknown as RuntimeBridge
    const ui = render(<GuideSetup bridge={bridge} onNavigate={vi.fn()} onClose={onClose}/>)
    return { ui, companionDashboard, onClose }
  }

  it('starts pointing from one tap without automatically picking an app', async () => {
    const { companionDashboard } = setup()
    const point = await screen.findByRole('button', { name: /只标出位置/ })
    expect(companionDashboard).toHaveBeenCalledOnce()
    fireEvent.click(point)
    expect(companionDashboard).toHaveBeenCalledWith({ operation: 'guideStart', mode: 'guide', voice: false, study: false })
  })

  it('only passes quick navigation and the selected package for the current session', async () => {
    const { ui, companionDashboard } = setup()
    fireEvent.change(await screen.findByRole('combobox'), { target: { value: 'example.reader' } })
    expect(screen.getByText(/打开「阅读器」/)).toBeVisible()
    fireEvent.click(screen.getByText('开始帮我操作'))
    expect(companionDashboard).toHaveBeenCalledWith({
      operation: 'guideStart', mode: 'drive', quickNavigation: true, launchPackage: 'example.reader', study: false, voice: false,
    })
    ui.unmount()
    const next = setup()
    expect(await screen.findByRole('combobox')).toHaveValue('')
    expect(next.companionDashboard).toHaveBeenCalledOnce()
  })

  it('rechecks the allowed apps after returning and drops a removed launch target', async () => {
    const { companionDashboard } = setup()
    fireEvent.change(await screen.findByRole('combobox'), { target: { value: 'example.maps' } })
    companionDashboard.mockResolvedValueOnce({ ...ready, apps: [ready.apps[0]] })
    fireEvent.focus(window)
    await waitFor(() => expect(screen.getByRole('combobox')).toHaveValue(''))
    fireEvent.click(screen.getByText('应用和更多选项'))
    fireEvent.click(screen.getByText('每次点击前先让我看'))
    expect(companionDashboard).toHaveBeenCalledWith({ operation: 'guideStart', mode: 'drive', study: false, voice: false })
  })

  function firstRun(passwordConfigured = false) {
    const state = {
      passwordConfigured, whitelistEnabled: true, allowedPackages: ['me.app'], alwaysAllowedPackages: ['me.app'],
    }
    const app = { ...ready.apps[0], selectable: true }
    const companionDashboard = vi.fn().mockResolvedValue(ready)
      .mockResolvedValueOnce({ status: 'packages', self: 'me.app' })
    const getAccessibilityAutomationState = vi.fn().mockResolvedValue(state)
    const listInstalledApplications = vi.fn().mockResolvedValue({ apps: [
      { ...app, packageName: 'me.app', label: '自己' }, app, { ...app, selectable: false, label: '不可用' },
    ], nextOffset: null })
    const setAccessibilityAutomationPackages = vi.fn().mockResolvedValue({ allowedPackages: ['me.app', app.packageName] })
    const bridge = { companionDashboard, listInstalledApplications, getAccessibilityAutomationState, setAccessibilityAutomationPackages }
    render(<GuideSetup bridge={bridge as unknown as RuntimeBridge} onNavigate={vi.fn()} onClose={vi.fn()}/>)
    return { ...bridge, state }
  }

  it('shows the scope, grants only the requested app and selects it without starting control', async () => {
    const { companionDashboard, setAccessibilityAutomationPackages, getAccessibilityAutomationState, state } = firstRun()
    const allow = await screen.findByRole('button', { name: '允许' })
    expect(screen.getByText(/控屏和自动操作/)).toBeVisible()
    expect(screen.queryByText('自己')).toBeNull()
    expect(screen.queryByText('不可用')).toBeNull()
    getAccessibilityAutomationState.mockResolvedValueOnce({ ...state, allowedPackages: ['me.app', 'other.app'] })
    fireEvent.click(allow)
    fireEvent.click(allow)
    await waitFor(() => expect(screen.getByRole('combobox')).toHaveValue('example.reader'))
    expect(setAccessibilityAutomationPackages).toHaveBeenCalledOnce()
    expect(setAccessibilityAutomationPackages).toHaveBeenCalledWith(['me.app', 'other.app', 'example.reader'], undefined)
    expect(companionDashboard).not.toHaveBeenCalledWith(expect.objectContaining({ operation: 'guideStart' }))
  })

  it('keeps an existing verification password requirement and rejects a changed selection', async () => {
    const { getAccessibilityAutomationState, state, setAccessibilityAutomationPackages } = firstRun(true)
    fireEvent.click(await screen.findByRole('button', { name: '允许' }))
    expect(setAccessibilityAutomationPackages).not.toHaveBeenCalled()
    const field = screen.getByLabelText('验证密码')
    fireEvent.change(field, { target: { value: 'test-input' } })
    getAccessibilityAutomationState.mockResolvedValueOnce({ ...state, passwordConfigured: false })
    fireEvent.click(screen.getByRole('button', { name: '允许并选中' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('未能保存')
    expect(field).toHaveValue('')
    expect(setAccessibilityAutomationPackages).not.toHaveBeenCalled()
  })
})
