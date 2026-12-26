import { act, renderHook } from '@testing-library/react'
import { defaultLanguage, useLanguage } from './i18n'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { LANGUAGE_STORAGE_KEY, readLanguage, saveLanguage, t } from './i18n'

describe('语言设置校验', () => {
  beforeEach(() => window.localStorage.clear())

  it('拒绝无效或过长的语言值', () => {
    for (const value of ['fr', '../en', '<script>', 'en'.repeat(2000)]) {
      expect(saveLanguage(value)).toBe(false)
      window.localStorage.setItem(LANGUAGE_STORAGE_KEY, value)
      expect(readLanguage()).toBeNull()
    }
  })

  it('输入重绘共享语言快照，应用内、系统和其他页面的语言修改立即生效', () => {
    saveLanguage('en')
    const hook = renderHook(() => [useLanguage(), t('运行时 {0}', 'v1')])
    const read = vi.spyOn(window.Storage.prototype, 'getItem')
    try {
      for (let i = 0; i < 20; i++) hook.rerender()
      expect(read).not.toHaveBeenCalledWith(LANGUAGE_STORAGE_KEY)
      expect(hook.result.current).toEqual(['en', 'Runtime v1'])
      act(() => { saveLanguage('zh-CN') })
      expect(hook.result.current).toEqual(['zh-CN', '运行时 v1'])
      window.localStorage.setItem(LANGUAGE_STORAGE_KEY, 'en')
      act(() => { window.dispatchEvent(new Event('storage')) })
      expect(hook.result.current).toEqual(['en', 'Runtime v1'])
      window.localStorage.removeItem(LANGUAGE_STORAGE_KEY)
      act(() => { window.dispatchEvent(new Event('languagechange')) })
      expect(hook.result.current[0]).toBe(defaultLanguage(navigator.languages))
    } finally {
      read.mockRestore()
      hook.unmount()
    }
    window.localStorage.setItem(LANGUAGE_STORAGE_KEY, 'zh-CN')
    expect(t('运行时 {0}', 'v1')).toBe('运行时 v1')
  })

  it('存储不可用时返回保存失败', () => {
    const storage = vi.spyOn(window.Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('存储不可用') })
    try { expect(saveLanguage('en')).toBe(false) } finally { storage.mockRestore() }
  })

  it('只翻译已知文案，插值保持数据本身', () => {
    expect(saveLanguage('en')).toBe(true)
    expect(t('运行时 {0}', 'v1')).toBe('Runtime v1')
    expect(t('用户输入')).toBe('用户输入')
    expect(t('constructor')).toBe('constructor')
    expect(saveLanguage('zh-CN')).toBe(true)
    expect(t('运行时 {0}', 'v1')).toBe('运行时 v1')
  })
})

it('优先采用系统列表中第一个受支持的语言', () => {
  expect(defaultLanguage(['fr-FR', 'en-GB', 'zh-CN'])).toBe('en')
  expect(defaultLanguage(['zh-Hant', 'en'])).toBe('zh-CN')
  expect(defaultLanguage([])).toBe('zh-CN')
})
