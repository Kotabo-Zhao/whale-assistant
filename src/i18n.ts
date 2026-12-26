import { useSyncExternalStore } from 'react'
import { english } from './locales/en'
import { observedPreference } from './observedPreference'

export type Language = 'zh-CN' | 'en'
export const LANGUAGE_STORAGE_KEY = 'dsh-mobile-language-v1'
const LANGUAGE_EVENT = 'dsh-language-change'

// 安全校验：仅接受支持的语言标识，不把存储内容作为资源路径或 HTML 使用。
export function readLanguage(): Language | null {
  try {
    const value = window.localStorage.getItem(LANGUAGE_STORAGE_KEY)
    return value === 'zh-CN' || value === 'en' ? value : null
  } catch {
    return null
  }
}

export function defaultLanguage(languages: readonly string[]): Language {
  for (const tag of languages) {
    const base = tag.toLowerCase().split(/[-_]/, 1)[0]
    if (base === 'en') return 'en'
    if (base === 'zh') return 'zh-CN'
  }
  return 'zh-CN'
}

function resolveLanguage(): Language {
  return readLanguage() ?? defaultLanguage(navigator.languages?.length ? navigator.languages : [navigator.language])
}

export function saveLanguage(value: string): boolean {
  if (value !== 'zh-CN' && value !== 'en') return false
  try {
    window.localStorage.setItem(LANGUAGE_STORAGE_KEY, value)
  } catch {
    return false
  }
  document.documentElement.lang = value
  window.dispatchEvent(new Event(LANGUAGE_EVENT))
  return true
}

const { subscribe, current: currentLanguage } = observedPreference(resolveLanguage, listener => {
  window.addEventListener(LANGUAGE_EVENT, listener)
  window.addEventListener('languagechange', listener)
  window.addEventListener('storage', listener)
  return () => {
    window.removeEventListener(LANGUAGE_EVENT, listener)
    window.removeEventListener('languagechange', listener)
    window.removeEventListener('storage', listener)
  }
})

export function useLanguage(): Language {
  return useSyncExternalStore(subscribe, currentLanguage, () => 'zh-CN')
}

// 仅对受控文案查表；插值仍由 React 转义，不使用 HTML 注入。
export function t(message: string, ...values: (string | number)[]): string {
  const text = currentLanguage() === 'en' && Object.hasOwn(english, message) ? english[message] : message
  return text.replace(/\{(\d+)\}/g, (placeholder, index: string) => String(values[Number(index)] ?? placeholder))
}
