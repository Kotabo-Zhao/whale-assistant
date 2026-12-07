import { render, screen } from '@testing-library/react'
import { beforeEach, describe, expect, it } from 'vitest'
import { QuietDayCard } from './QuietDayCard'
import { LANGUAGE_STORAGE_KEY } from '../i18n'

describe('QuietDayCard', () => {
  beforeEach(() => {
    window.localStorage.setItem(LANGUAGE_STORAGE_KEY, 'zh-CN')
  })

  it('shows local counts and an empty log without taking an alert role', async () => {
    render(<QuietDayCard load={() => Promise.resolve({ metrics: { notifications: { reminder: 2 }, notificationsDismissed: 1, unsolicitedMessages: 0 }, activity: [] })} />)
    expect(await screen.findByRole('heading', { name: '这周的安静程度' })).toBeInTheDocument()
    expect(screen.getByText(/今天的通知 2/)).toBeInTheDocument()
    expect(screen.getByText('还没有记录。它安静做事时会出现在这里。')).toBeInTheDocument()
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('tolerates the companion dashboard mock shape', async () => {
    render(<QuietDayCard load={() => Promise.resolve({ metrics: {}, activity: [] })} />)
    expect(await screen.findByText(/今天的通知 0/)).toBeInTheDocument()
  })
})
