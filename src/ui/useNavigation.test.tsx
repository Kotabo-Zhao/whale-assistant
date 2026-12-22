import { StrictMode } from 'react'
import { act, renderHook, waitFor } from '@testing-library/react'
import { beforeEach, expect, it, vi } from 'vitest'
import { pageState } from '../personal/history'
import { routeFrom, useBackLayer, useNavigation } from './useNavigation'

beforeEach(() => { history.replaceState({}, '', '/') })
function systemBack() {
  const event = new Event('whale:system-back', { cancelable: true })
  act(() => { window.dispatchEvent(event) })
  return event.defaultPrevented
}

it('preserves the actual caller and consumes each system Back exactly once', async () => {
  const { result } = renderHook(useNavigation, { wrapper: StrictMode })
  expect(systemBack()).toBe(false)
  act(() => {
    result.current.setActiveView('assistant-persona')
    result.current.setActiveView('settings')
    result.current.setActiveView('settings-runtime')
    result.current.setActiveView('settings-runtime')
  })
  const back = vi.spyOn(history, 'back')
  expect(systemBack()).toBe(true)
  expect(systemBack()).toBe(true)
  expect(back).toHaveBeenCalledTimes(1)
  await waitFor(() => expect(result.current.activeView).toBe('settings'))
  act(() => result.current.backToView('whale-chat'))
  await waitFor(() => expect(result.current.activeView).toBe('assistant-persona'))
  expect(systemBack()).toBe(true)
  await waitFor(() => expect(result.current.activeView).toBe('whale-chat'))
  expect(systemBack()).toBe(false)
  back.mockRestore()
})

it('closes the top layer before its owner and leaves a busy dialog in place', async () => {
  const parent = vi.fn()
  const child = vi.fn()
  const { rerender } = renderHook(({ first, second, busy }) => {
    useNavigation()
    useBackLayer(first, parent)
    useBackLayer(second, child, busy)
  }, { initialProps: { first: true, second: false, busy: false }, wrapper: StrictMode })
  await waitFor(() => expect(pageState().whaleLayer).toBeTruthy())
  const token = pageState().whaleLayer
  rerender({ first: true, second: true, busy: true })
  await waitFor(() => expect(pageState().whaleLayer).not.toBe(token))
  const next = pageState().whaleLayer
  const pop = new Promise<void>(resolve => window.addEventListener('popstate', () => resolve(), { once: true }))
  expect(systemBack()).toBe(true)
  await pop
  expect(pageState().whaleLayer).toBe(next)
  expect(child).not.toHaveBeenCalled()
  rerender({ first: true, second: true, busy: false })
  expect(systemBack()).toBe(true)
  await waitFor(() => expect(child).toHaveBeenCalledOnce())
  expect(parent).not.toHaveBeenCalled()
  rerender({ first: true, second: false, busy: false })
  expect(pageState().whaleLayer).toBe(token)
  expect(systemBack()).toBe(true)
  await waitFor(() => expect(parent).toHaveBeenCalledOnce())
  expect(systemBack()).toBe(false)
})

it('consumes a sheet when going to a destination without leaving a duplicate home entry', async () => {
  const { result, rerender } = renderHook(open => {
    const nav = useNavigation()
    useBackLayer(open && nav.activeView === 'agenda', () => {})
    return nav
  }, { initialProps: true })
  act(() => result.current.setActiveView('agenda'))
  await waitFor(() => expect(pageState().whaleLayer).toBeTruthy())
  act(() => result.current.setActiveView('assistant-tasks'))
  rerender(false)
  expect(pageState()).toEqual({ dshView: 'assistant-tasks', parent: 'agenda', routeDepth: 2 })
  expect(systemBack()).toBe(true)
  await waitFor(() => expect(result.current.activeView).toBe('agenda'))
  expect(pageState().whaleLayer).toBeUndefined()
  expect(systemBack()).toBe(true)
  await waitFor(() => expect(result.current.activeView).toBe('whale-chat'))
})

it('ignores unrecognized native destinations and malformed entries', () => {
  expect(routeFrom({ dshView: 'bad' }, '#agenda')).toBe('agenda')
  expect(routeFrom({ dshView: 'assistant-persona' }, '#unknown')).toBe('assistant-persona')
  expect(routeFrom({}, '#__proto__')).toBe('whale-chat')
})

it('replaces sibling tabs, restores the open conversation and keeps one back step for details', async () => {
  const { result } = renderHook(useNavigation)
  expect(result.current.activeView).toBe('whale-chat')
  act(() => result.current.selectTab('assistant-tasks'))
  const push = vi.spyOn(history, 'pushState')
  act(() => {
    for (let i = 0; i < 20; i++) result.current.selectTab(i % 2 ? 'assistant-tasks' : 'settings')
  })
  expect(push).not.toHaveBeenCalled()
  push.mockRestore()
  expect(pageState()).toEqual({ dshView: 'assistant-tasks', parent: 'whale-chat', routeDepth: 1 })
  act(() => result.current.setActiveView('agenda'))
  expect(systemBack()).toBe(true)
  await waitFor(() => expect(result.current.activeView).toBe('assistant-tasks'))
  act(() => result.current.selectTab('whale-chat'))
  await waitFor(() => expect(result.current.activeView).toBe('whale-chat'))
  expect(systemBack()).toBe(false)
})

it('returns from a task directly to the one chat root without duplicating it', async () => {
  const { result } = renderHook(useNavigation)
  act(() => {
    result.current.selectTab('assistant-tasks')
    result.current.setActiveView('agenda')
    result.current.setActiveView('whale-chat')
  })
  await waitFor(() => expect(result.current.activeView).toBe('whale-chat'))
  expect(systemBack()).toBe(false)
})

it('returns straight to chat after switching sidebar tabs from nested settings', async () => {
  const { result } = renderHook(useNavigation)
  act(() => {
    result.current.selectTab('settings')
    result.current.setActiveView('settings-runtime')
    result.current.setActiveView('settings-runtime-keepalive')
    result.current.selectTab('tools')
  })
  await waitFor(() => expect(result.current.activeView).toBe('tools'))
  expect(pageState()).toEqual({ dshView: 'tools', parent: 'whale-chat', routeDepth: 1 })
  expect(systemBack()).toBe(true)
  await waitFor(() => expect(result.current.activeView).toBe('whale-chat'))
  expect(systemBack()).toBe(false)
})
