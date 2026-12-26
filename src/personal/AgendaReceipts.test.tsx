import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { saveLanguage } from '../i18n'
import type { RuntimeBridge, WhaleNativeChatStep } from '../platform/types'
import { AgendaReceipts } from './AgendaReceipts'

const a = '860f3264-ae40-4a38-bc19-84136f511e28'
const b = '2278ee73-61df-48cf-ac33-f8a3b30d8a62'
const reminder: WhaleNativeChatStep = {
  tool: 'whale_reminder_set', label: '已设提醒 · 2027-01-02 19:30', ok: true, durationMs: 10, detail: 'reminders:' + a,
  agenda: { title: '取书', localTime: '2027-01-02T19:30', change: 'created', repeat: 'once' },
}
const task: WhaleNativeChatStep = {
  tool: 'whale_secretary_add', label: '已添加待办', ok: true, durationMs: 12, detail: 'tasks:' + b, agenda: { title: '买牛奶' },
}
afterEach(() => { act(() => { saveLanguage('zh-CN') }) })

describe('verified agenda receipts', () => {
  it('opens each saved record, keeps user text literal and shows only the final version', () => {
    const open = vi.fn()
    const revised: WhaleNativeChatStep = { ...reminder, agenda: {
      title: '**取书** [地图](https://example.org)', localTime: '2027-01-02T20:10', change: 'updated',
      repeat: 'once', checkNotifications: true,
    } }
    render(<AgendaReceipts open={open} steps={[reminder, task, { ...task, detail: 'tasks:' + a, agenda: { title: '带杯子' } }, revised]}/>)
    expect(screen.getAllByRole('button')).toHaveLength(3)
    expect(screen.getByText('已修改提醒 · 2027-01-02 20:10')).toBeVisible()
    expect(screen.getByText('请检查通知设置')).toBeVisible()
    expect(screen.queryByText(/19:30/)).toBeNull()
    expect(screen.queryByRole('link')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: /查看提醒.*取书/ }))
    fireEvent.click(screen.getByRole('button', { name: /查看待办.*买牛奶/ }))
    expect(open.mock.calls).toEqual([[{ kind: 'reminders', id: a }], [{ kind: 'tasks', id: b }]])
  })

  it('offers a single, user-initiated notification action and rechecks the current setting on resume', async () => {
    const notify = vi.fn()
    const companionDashboard = vi.fn().mockResolvedValueOnce({ notificationStatus: 'PERMISSION_DENIED' })
      .mockResolvedValue({ notificationStatus: 'READY' })
    const bridge = { companionDashboard } as unknown as RuntimeBridge
    const row = { ...reminder, agenda: { ...reminder.agenda!, checkNotifications: true } }
    render(<AgendaReceipts steps={[row, { ...row, detail: 'reminders:' + b }]} open={vi.fn()} access={{ bridge, notify }}/>)
    const enable = await screen.findByRole('button', { name: /开启通知/ })
    expect(companionDashboard).toHaveBeenCalledWith({ operation: 'reminderHealth' })
    expect(notify).not.toHaveBeenCalled()
    fireEvent.click(enable)
    expect(notify).toHaveBeenCalledWith(true)
    await act(() => {
      window.dispatchEvent(new Event('whale:notifications-changed'))
      return Promise.resolve()
    })
    expect(screen.queryByText('开启通知')).toBeNull()
    expect(screen.queryByText('请检查通知设置')).toBeNull()
    expect(screen.getAllByRole('button', { name: /查看提醒/ })).toHaveLength(2)
  })

  it('translates new and old records on the fly without translating saved titles', () => {
    render(<AgendaReceipts open={vi.fn()} steps={[
      { ...reminder, agenda: undefined, label: '已设提醒 · 2027-01-02 19:30 · 请检查通知设置' },
      { ...reminder, detail: 'routines:' + b, agenda: { title: '开会', localTime: '2027-01-02T09:00',
        repeat: 'weekly', weekday: 5, change: 'unchanged' } }, task,
    ]}/>)
    act(() => { saveLanguage('en') })
    expect(screen.getByText('Reminder set · 2027-01-02 19:30 · Check notification settings')).toBeVisible()
    expect(screen.getByText('Already scheduled · Every Fri 09:00')).toBeVisible()
    expect(screen.getByRole('button', { name: 'Open reminder · 开会' })).toBeVisible()
    expect(screen.getByRole('button', { name: 'Open to-do · 买牛奶' })).toBeVisible()
    expect(screen.queryByText(/已添加待办|已设提醒/)).toBeNull()
  })

  it('does not infer writes from a label, malformed ID, mismatched tool or failure', () => {
    render(<AgendaReceipts open={vi.fn()} steps={[
      { ...reminder, detail: undefined }, { ...reminder, ok: false }, { ...task, detail: 'reminders:' + a },
      { ...reminder, detail: 'tasks:' + b }, { ...task, detail: 'tasks:undefined' },
      { ...reminder, tool: 'whale_reminder_list' },
    ]}/>)
    expect(screen.queryByRole('button')).toBeNull()
  })
})
