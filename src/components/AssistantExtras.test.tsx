import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { TaskProgressOptions, VoiceOptions } from './AssistantExtras'
import { WhaleAutonomyCard } from './WhaleAutonomyCard'
import { previewControls } from '../platform/dayPreview'
import { runtimeBridge } from '../platform/native'

vi.mock('../platform/native', () => ({
  runtimeBridge: {
    getPetSize: vi.fn(), setPetSize: vi.fn(), companionDashboard: vi.fn(),
    getVoiceConfig: vi.fn(), saveVoiceConfig: vi.fn(), requestRecordAudioPermission: vi.fn(),
  },
}))

const dashboard = vi.mocked(runtimeBridge.companionDashboard)
const setSize = vi.mocked(runtimeBridge.setPetSize!)
const size = (sizeDp: number) => ({ ok: true, appliedLive: false, sizeDp })
const progress = { ok: true, nativeNotif: true, floatingIsland: false }

describe('Assistant controls', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    Object.assign(runtimeBridge, previewControls())
    vi.mocked(runtimeBridge.getPetSize!).mockResolvedValue({ sizeDp: 88, minDp: 44, maxDp: 160 })
    vi.mocked(runtimeBridge.getVoiceConfig!).mockResolvedValue({
      configured: false, baseUrl: '', hasRecordPermission: false, autoSpeakPet: false, speed: 1, voice: '',
    })
    dashboard.mockResolvedValue(progress)
    localStorage.clear()
  })

  it('a suggested preset must be selected, then uses a single native call', async () => {
    const write = vi.spyOn(runtimeBridge, 'setCompanionPreset')
    const own = vi.spyOn(runtimeBridge, 'setCompanionQuickSetting')
    render(<WhaleAutonomyCard requested="balanced"/>)
    const option = await screen.findByRole('radio', { name: '工具与记忆' })
    expect(option).not.toBeChecked()
    expect(write).not.toHaveBeenCalled()
    fireEvent.click(option)
    await waitFor(() => expect(option).toBeChecked())
    expect(write).toHaveBeenCalledOnce()
    expect(write).toHaveBeenCalledWith('balanced')
    expect(own).not.toHaveBeenCalled()
    expect(await runtimeBridge.getCompanionQuickSettings()).toMatchObject({
      masterPetFullAccess: true, masterMemoryAndRag: true, masterProactiveAndNotify: false,
      automaticUsageMemory: false, automaticNotificationMemory: false,
    })
  })

  it('uses actual state after a failed notification write without claiming success', async () => {
    render(<TaskProgressOptions/>)
    expect(dashboard).not.toHaveBeenCalled()
    fireEvent.click(screen.getByText('任务进度显示'))
    const button = await screen.findByRole('button', { name: '系统实况通知' })
    dashboard.mockRejectedValueOnce(new Error('not saved'))
    fireEvent.click(button)
    expect(await screen.findByRole('alert')).toHaveTextContent('暂时无法确认')
    expect(button).toHaveAttribute('aria-pressed', 'true')
    expect(dashboard).toHaveBeenCalledTimes(3)
    dashboard.mockResolvedValue({ ...progress, nativeNotif: false })
    fireEvent.click(button)
    await waitFor(() => expect(button).toHaveAttribute('aria-pressed', 'false'))
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('coalesces fast slider writes and restores the value from Android on failure', async () => {
    let reply!: (value: ReturnType<typeof size>) => void
    setSize.mockReturnValueOnce(new Promise(resolve => { reply = resolve }))
      .mockResolvedValueOnce(size(121)).mockRejectedValueOnce(new Error('unavailable'))
    render(<VoiceOptions/>)
    fireEvent.click(screen.getByText('语音和桌宠大小'))
    const slider = await screen.findByRole('slider')
    for (const value of [90, 98, 110, 121]) fireEvent.change(slider, { target: { value } })
    expect(slider).toHaveValue('121')
    expect(setSize).toHaveBeenCalledOnce()
    await act(async () => { reply(size(90)); await Promise.resolve() })
    await waitFor(() => expect(setSize).toHaveBeenCalledTimes(2))
    expect(setSize).toHaveBeenLastCalledWith(121)
    expect(slider).toHaveValue('121')
    vi.mocked(runtimeBridge.getPetSize!).mockResolvedValue({ sizeDp: 120, minDp: 44, maxDp: 160 })
    fireEvent.change(slider, { target: { value: 140 } })
    expect(await screen.findByRole('alert')).toHaveTextContent('暂时无法确认桌宠大小')
    expect(slider).toHaveValue('120')
  })

  it('keeps the existing engine until TinyASR model installation is confirmed', async () => {
    const initial = {
      configured: true, baseUrl: '', hasRecordPermission: true, autoSpeakPet: false, speed: 1, voice: '',
      asrEngine: 'auto' as const, tinyAsrAvailable: true, tinyAsrReady: false,
    }
    vi.mocked(runtimeBridge.getVoiceConfig!).mockResolvedValue(initial)
    vi.mocked(runtimeBridge.saveVoiceConfig!).mockRejectedValueOnce(new Error('download'))
      .mockResolvedValueOnce({ ...initial, asrEngine: 'tinyasr', tinyAsrReady: true })
    render(<VoiceOptions/>)
    fireEvent.click(screen.getByText('语音和桌宠大小'))
    const engine = await screen.findByLabelText('语音识别引擎')
    expect(engine).toHaveValue('auto')
    fireEvent.change(engine, { target: { value: 'tinyasr' } })
    expect(await screen.findByText('安装或切换失败，请检查网络和存储后重试。')).toBeVisible()
    expect(engine).toHaveValue('auto')
    fireEvent.change(engine, { target: { value: 'tinyasr' } })
    await waitFor(() => expect(engine).toHaveValue('tinyasr'))
    expect(runtimeBridge.saveVoiceConfig).toHaveBeenLastCalledWith({ asrEngine: 'tinyasr' })
  })

  it('keeps failed input available for correction and clears it on close', async () => {
    vi.mocked(runtimeBridge.saveVoiceConfig!).mockRejectedValueOnce(new Error('storage'))
    render(<VoiceOptions/>)
    fireEvent.click(screen.getByText('语音和桌宠大小'))
    const input = await screen.findByLabelText('语音 API Key')
    fireEvent.change(input, { target: { value: 'test-input' } })
    fireEvent.click(screen.getByRole('button', { name: '保存' }))
    expect(await screen.findByText('未能保存，请重试')).toBeVisible()
    expect(input).toHaveValue('test-input')
    fireEvent.click(screen.getByText('语音和桌宠大小'))
    await waitFor(() => expect(input).toHaveValue(''))
  })
})
