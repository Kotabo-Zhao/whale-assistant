import { beforeEach, describe, expect, it } from 'vitest'
import {
  DEFAULT_THINKING_EFFORT,
  THINKING_EFFORT_STORAGE_KEY,
  parseThinkingEffort,
  readThinkingEffort,
  saveThinkingEffort,
} from './thinkingIntensity'
import { THEME_STORAGE_KEY } from '../theme'

describe('thinking intensity preference', () => {
  beforeEach(() => {
    window.localStorage.clear()
  })

  it('defaults to high, matching the current DeepSeek default', () => {
    expect(DEFAULT_THINKING_EFFORT).toBe('high')
    expect(readThinkingEffort()).toBe('high')
    window.localStorage.setItem(THINKING_EFFORT_STORAGE_KEY, 'not-a-level')
    expect(readThinkingEffort()).toBe('high')
    window.localStorage.setItem(THINKING_EFFORT_STORAGE_KEY, '')
    expect(readThinkingEffort()).toBe('high')
  })

  it('persists a chosen level and folds official aliases onto real buckets', () => {
    expect(saveThinkingEffort('max')).toBe('max')
    expect(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY)).toBe('max')
    expect(readThinkingEffort()).toBe('max')

    expect(saveThinkingEffort('minimal')).toBe('low')
    expect(readThinkingEffort()).toBe('low')
    expect(saveThinkingEffort('medium')).toBe('high')
    expect(readThinkingEffort()).toBe('high')
    expect(saveThinkingEffort('ultra')).toBe('max')
    expect(parseThinkingEffort('off')).toBe('none')
    expect(parseThinkingEffort('xhigh')).toBe('high')
    expect(parseThinkingEffort('nope')).toBeNull()
  })

  it('rejects unknown values without erasing a saved choice or the theme key', () => {
    window.localStorage.setItem(THEME_STORAGE_KEY, 'dark')
    expect(saveThinkingEffort('low')).toBe('low')
    expect(saveThinkingEffort('banana')).toBeNull()
    expect(window.localStorage.getItem(THINKING_EFFORT_STORAGE_KEY)).toBe('low')
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')
  })

  it('keeps the default when storage throws', () => {
    const original = window.localStorage
    Object.defineProperty(window, 'localStorage', {
      configurable: true,
      value: {
        getItem: () => { throw new Error('blocked') },
        setItem: () => { throw new Error('blocked') },
        clear: () => {},
        removeItem: () => {},
        key: () => null,
        length: 0,
      },
    })
    try {
      expect(readThinkingEffort()).toBe('high')
      expect(saveThinkingEffort('max')).toBeNull()
    } finally {
      Object.defineProperty(window, 'localStorage', { configurable: true, value: original })
    }
  })
})
