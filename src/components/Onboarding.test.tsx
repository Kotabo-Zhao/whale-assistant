import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { Onboarding } from './Onboarding'
import type { RuntimeState } from '../platform/types'
import { LANGUAGE_STORAGE_KEY } from '../i18n'

const clipboard = vi.hoisted(() => vi.fn<() => Promise<string>>())
vi.mock('../platform/native', () => ({ readCredentialClipboard: clipboard }))

const runtime = { phase: 'missing' } as unknown as RuntimeState

function renderCard() {
  const onDone = vi.fn()
  render(
    <Onboarding
      busy={null}
      runtime={runtime}
      settings={null}
      onInstall={() => undefined}
      onOpenLibrary={() => undefined}
      onOpenPet={() => undefined}
      onDone={onDone}
    />,
  )
  return { onDone }
}

describe('Onboarding', () => {
  beforeEach(() => {
    window.localStorage.setItem(LANGUAGE_STORAGE_KEY, 'zh-CN')
    window.dispatchEvent(new Event('dsh-language-change'))
  })

  it('stays a dismissible card and does not trap the page', () => {
    const { onDone } = renderCard()
    const card = document.querySelector('.onboarding-dialog')
    expect(card).not.toBeNull()
    expect(card?.getAttribute('aria-modal')).toBeNull()
    expect(screen.getByRole('heading', { name: '欢迎使用鲸鱼助手' })).toBeInTheDocument()
    expect(screen.queryByText('安装运行时')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '先开始用' }))
    expect(onDone).toHaveBeenCalledOnce()
  })

  it('offers Chinese when the interface language is English', () => {
    window.localStorage.setItem(LANGUAGE_STORAGE_KEY, 'en')
    window.dispatchEvent(new Event('dsh-language-change'))
    renderCard()
    fireEvent.click(screen.getByRole('button', { name: '切换到中文' }))
    expect(window.localStorage.getItem(LANGUAGE_STORAGE_KEY)).toBe('zh-CN')
  })
})
it('pastes and explicitly saves a normalized key in first-run configuration', async () => {
  clipboard.mockResolvedValue('  "unit-test-key-123"  ')
  const onSaveSettings = vi.fn().mockResolvedValue(true), onDone = vi.fn()
  render(<Onboarding busy={null} runtime={runtime} settings={{manifestUrl:'',manifestSha256:'',keepScreenAwake:true,terminalFontSize:14,configuredModelProviders:[]}} onInstall={() => undefined} onDone={onDone} onSaveSettings={onSaveSettings} />)
  fireEvent.click(screen.getByRole('button', {name:'配置 AI 对话'}))
  fireEvent.click(screen.getByRole('button', {name:'粘贴密钥'}))
  const save = screen.getByRole('button', {name:'保存 API Key'})
  await waitFor(() => expect(save).toBeEnabled())
  expect(onSaveSettings).not.toHaveBeenCalled()
  fireEvent.click(save)
  await waitFor(() => expect(onDone).toHaveBeenCalledOnce())
  expect(onSaveSettings).toHaveBeenCalledWith(expect.objectContaining({providerApiKeys:{deepseek:'unit-test-key-123'}}))
})
