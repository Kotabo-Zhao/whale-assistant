import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { arriveAtShell, beforeEachAppTest, bridge } from './__tests__/appTestHarness'
import { App } from './App'

vi.mock('./platform/native', () => ({ runtimeBridge: bridge }))

describe('三栏主导航', () => {
  beforeEach(beforeEachAppTest)
  afterEach(() => { vi.restoreAllMocks() })

  it('打开就能聊，三个入口位置固定，切换后继续同一份草稿', async () => {
    render(<App />)
    await arriveAtShell()
    const tabs = () => within(screen.getByRole('navigation', { name: '应用导航' }))
    const active = (name: string) => {
      expect(tabs().getAllByRole('button').map(button => button.getAttribute('aria-label')))
        .toEqual(['小鲸', '安排', '我的'])
      expect(tabs().getByRole('button', { current: 'page' })).toHaveAccessibleName(name)
      expect(screen.queryByRole('button', { name: '返回' })).not.toBeInTheDocument()
    }
    const composer = await screen.findByRole('textbox', { name: '输入消息' }, { timeout: 5000 })
    active('小鲸')
    const text = '帮我复习昨天的错词，先别告诉我答案'
    fireEvent.change(composer, { target: { value: text } })
    for (const name of ['安排', '我的', '小鲸']) {
      fireEvent.click(tabs().getByRole('button', { name }))
      await waitFor(() => active(name))
      if (name !== '小鲸') expect(screen.queryByRole('textbox', { name: '输入消息' })).toBeNull()
    }
    expect(screen.getByRole('textbox', { name: '输入消息' })).toHaveValue(text)
  })
})
