import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { WhaleAutonomyCard } from './WhaleAutonomyCard'

import type { CompanionQuickSettings } from '../platform/types'

const mockGet = vi.fn<() => Promise<CompanionQuickSettings>>()
const mockSet = vi.fn<(field: keyof CompanionQuickSettings, value: boolean) => Promise<CompanionQuickSettings>>()

vi.mock('../platform/native', () => ({
  runtimeBridge: {
    getCompanionQuickSettings: () => mockGet(),
    setCompanionQuickSetting: (field: keyof CompanionQuickSettings, value: boolean) => mockSet(field, value),
  },
}))

const baseSnapshot = {
  memoryEnabled: true,
  bubbleMemoryAccess: true,
  notificationBubbles: false,
  candidateNotifications: false,
  notificationCapture: false,
  knowledgeModelAccess: true,
  knowledgeModelWrite: true,
  contextFollowup: true,
  notificationMemorySuggestions: false,
  automaticNotificationMemory: false,
  automaticUsageMemory: false,
  automaticAssistantMemory: true,
  reminders: false,
  quietHoursEnabled: false,
  masterPetFullAccess: true,
  masterMemoryAndRag: true,
  masterProactiveAndNotify: false,
}

describe('WhaleAutonomyCard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    window.localStorage.clear()
    mockGet.mockResolvedValue(baseSnapshot)
    mockSet.mockImplementation((field: string, value: boolean) =>
      Promise.resolve({ ...baseSnapshot, [field]: value }),
    )
  })

  it('renders 3 master permission switches and syncs initial native state', async () => {
    render(<WhaleAutonomyCard />)
    const switches = await screen.findAllByRole('switch')
    expect(switches).toHaveLength(3)
    await waitFor(() => {
      expect((switches[0] as HTMLInputElement).checked).toBe(true)
      expect((switches[1] as HTMLInputElement).checked).toBe(true)
      expect((switches[2] as HTMLInputElement).checked).toBe(false)
    })
  })

  it('toggles a master switch and calls setCompanionQuickSetting once', async () => {
    render(<WhaleAutonomyCard />)
    const switches = await screen.findAllByRole('switch')
    fireEvent.click(switches[2])
    await waitFor(() => {
      expect(mockSet).toHaveBeenCalledWith('masterProactiveAndNotify', true)
    })
  })

  it('enables all 3 master switches when selecting fluent preset', async () => {
    render(<WhaleAutonomyCard />)
    const radios = await screen.findAllByRole('radio')
    fireEvent.click(radios[0])
    await waitFor(() => {
      expect(mockSet).toHaveBeenCalledWith('masterPetFullAccess', true)
      expect(mockSet).toHaveBeenCalledWith('masterMemoryAndRag', true)
      expect(mockSet).toHaveBeenCalledWith('masterProactiveAndNotify', true)
    })
  })

  it('shows the native state even if an older preset was stored', async () => {
    window.localStorage.setItem('whale.autonomyPreset.v1', 'fluent')
    render(<WhaleAutonomyCard />)
    expect(await screen.findByRole('radio', { checked: true })).toHaveAccessibleName('工具与记忆')
    fireEvent.click(screen.getAllByRole('switch')[0])
    expect(await screen.findByText('已单独设置，以下方开关为准。')).toBeVisible()
    expect(screen.queryByRole('radio', { checked: true })).toBeNull()
    expect(mockSet).toHaveBeenCalledTimes(1)
  })

  it('identifies partial settings without changing them on load', async () => {
    mockGet.mockResolvedValueOnce({ ...baseSnapshot, partialMemory: true, automaticAssistantMemory: false })
    render(<WhaleAutonomyCard/>)
    expect(await screen.findByText('部分开启')).toBeVisible()
    expect(screen.queryByRole('radio', { checked: true })).toBeNull()
    expect(mockSet).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('switch', { name: /记忆与资料/ }))
    await waitFor(() => expect(mockSet).toHaveBeenCalledWith('masterMemoryAndRag', false))
  })

  it('does not suggest any grants when permission lookup fails and retries without writing', async () => {
    mockGet.mockRejectedValueOnce(new Error('offline'))
    render(<WhaleAutonomyCard />)
    const retry = await screen.findByRole('button', { name: '权限读取失败，点此重试' })
    expect(screen.queryByRole('switch')).toBeNull()
    fireEvent.click(retry)
    expect(await screen.findAllByRole('switch')).toHaveLength(3)
    expect(mockSet).not.toHaveBeenCalled()
  })

  it('does not mark a partly applied preset as active', async () => {
    mockSet.mockRejectedValueOnce(new Error('busy'))
    render(<WhaleAutonomyCard />)
    fireEvent.click(await screen.findByRole('radio', { name: '全部开启' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('上次更改未能确认')
    expect(screen.getByRole('radio', { checked: true })).toHaveAccessibleName('工具与记忆')
    expect(screen.queryByText('已生效')).toBeNull()
  })

  it('triggers system permission shortcut callbacks', async () => {
    const onOverlay = vi.fn()
    const onA11y = vi.fn()
    const onNotify = vi.fn()
    render(
      <WhaleAutonomyCard
        onOpenOverlay={onOverlay}
        onOpenAccessibility={onA11y}
        onOpenNotifications={onNotify}
      />,
    )
    await screen.findAllByRole('switch')
    fireEvent.click(screen.getByText('悬浮桌宠权限'))
    fireEvent.click(screen.getByText('无障碍屏控'))
    fireEvent.click(screen.getByText('系统权限与备份'))
    expect(onOverlay).toHaveBeenCalledTimes(1)
    expect(onA11y).toHaveBeenCalledTimes(1)
    expect(onNotify).toHaveBeenCalledTimes(1)
  })
})
