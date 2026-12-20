import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { THINKING_EFFORT_STORAGE_KEY } from '../chat/thinkingIntensity'
import { THEME_STORAGE_KEY } from '../theme'
import { ThinkingIntensitySettings } from './ThinkingIntensitySettings'

const getThinkingEffort = vi.hoisted(() => vi.fn<() => Promise<{ effort: string; saved: boolean }>>())
const setThinkingEffort = vi.hoisted(() => vi.fn<(effort: string) => Promise<{ effort: string }>>())

vi.mock('../platform/native', () => ({
  runtimeBridge: {
    getThinkingEffort: (): Promise<{ effort: string; saved: boolean }> => getThinkingEffort(),
    setThinkingEffort: (effort: string): Promise<{ effort: string }> => setThinkingEffort(effort),
  },
}))

describe('ThinkingIntensitySettings', () => {
  beforeEach(() => {
    window.localStorage.clear()
    getThinkingEffort.mockReset()
    setThinkingEffort.mockReset()
    getThinkingEffort.mockResolvedValue({ effort: 'high', saved: false })
    setThinkingEffort.mockImplementation((effort: string) => Promise.resolve({ effort }))
  })

  it('shows automatic as the selected default and persists a new level', async () => {
    render(<ThinkingIntensitySettings />)
    const auto = await screen.findByRole('radio', { name: /自动选择/ })
    expect(auto).toHaveAttribute('aria-checked', 'true')
    await waitFor(() => expect(getThinkingEffort).toHaveBeenCalled())
    expect(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY)).toBeNull()
    expect(screen.getByRole('radio', { name: /最强思考/ })).toHaveAttribute('aria-checked', 'false')

    fireEvent.click(screen.getByRole('radio', { name: /最强思考/ }))
    await waitFor(() => {
      expect(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY)).toBe('max')
    })
    expect(setThinkingEffort).toHaveBeenCalledWith('max')
    expect(screen.getByRole('radio', { name: /最强思考/ })).toHaveAttribute('aria-checked', 'true')
  })

  it('clears a manual override in both stores and rolls it back on failure', async () => {
    window.localStorage.setItem(THINKING_EFFORT_STORAGE_KEY, 'high')
    getThinkingEffort.mockResolvedValue({ effort: 'high', saved: true })
    render(<ThinkingIntensitySettings />)
    const auto = await screen.findByRole('radio', { name: /自动选择/ })
    setThinkingEffort.mockRejectedValueOnce(new Error('offline'))
    fireEvent.click(auto)
    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY)).toBe('high')
    expect(auto).toHaveAttribute('aria-checked', 'false')
    fireEvent.click(auto)
    await waitFor(() => expect(auto).toBeEnabled())
    expect(setThinkingEffort).toHaveBeenLastCalledWith('auto')
    expect(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY)).toBeNull()
    expect(auto).toHaveAttribute('aria-checked', 'true')
  })

  it('adopts the native preference and leaves the theme key alone', async () => {
    window.localStorage.setItem(THEME_STORAGE_KEY, 'dark')
    window.localStorage.setItem(THINKING_EFFORT_STORAGE_KEY, 'low')
    getThinkingEffort.mockResolvedValue({ effort: 'none', saved: true })
    render(<ThinkingIntensitySettings />)
    await waitFor(() => {
      expect(screen.getByRole('radio', { name: /关闭思考/ })).toHaveAttribute('aria-checked', 'true')
    })
    expect(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY)).toBe('none')
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')
  })
})
