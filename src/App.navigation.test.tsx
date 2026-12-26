import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { arriveAtShell, beforeEachAppTest, bridge } from './__tests__/appTestHarness'
import { App } from './App'

vi.mock('./platform/native', () => ({ runtimeBridge: bridge }))

describe('经典主导航', () => {
  beforeEach(beforeEachAppTest)
  afterEach(() => { vi.restoreAllMocks() })

  it('打开就能聊，四个入口位置固定，切换后继续同一份草稿', async () => {
    render(<App />)
    await arriveAtShell()
    const tabs = () => within(screen.getByRole('navigation', { name: '底部导航' }))
    const active = (name: string) => {
      expect(tabs().getAllByRole('button').map(button => button.getAttribute('aria-label')))
        .toEqual(['对话', '安排', '工具', '我的'])
      expect(tabs().getByRole('button', { current: 'page' })).toHaveAccessibleName(name)
      expect(screen.queryByRole('button', { name: '返回' })).not.toBeInTheDocument()
    }
    const composer = await screen.findByRole('textbox', { name: '输入消息' }, { timeout: 5000 })
    active('对话')
    const text = '帮我复习昨天的错词，先别告诉我答案'
    fireEvent.change(composer, { target: { value: text } })
    for (const name of ['安排', '工具', '我的', '对话']) {
      fireEvent.click(tabs().getByRole('button', { name }))
      await waitFor(() => active(name))
      if (name === '安排') {
        expect(screen.getByRole('button', { name: '新建提醒' })).toBeInTheDocument()
        expect(screen.getByRole('button', { name: '待办' })).toBeInTheDocument()
      }
      if (name !== '对话') expect(screen.queryByRole('textbox', { name: '输入消息' })).toBeNull()
    }
    expect(screen.getByRole('textbox', { name: '输入消息' })).toHaveValue(text)
  })
})
