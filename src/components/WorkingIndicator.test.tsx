import { WORK_PHRASES, workStatusLabel } from '../chat/workingStatus'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { WorkingIndicator } from './WorkingIndicator'

function mockMotion(matches: boolean) {
  Object.defineProperty(window, 'matchMedia', {
    configurable: true,
    writable: true,
    value: (query: string) => ({
      matches: query.includes('prefers-reduced-motion') ? matches : false,
      media: query,
      onchange: null,
      addListener: () => {},
      removeListener: () => {},
      addEventListener: () => {},
      removeEventListener: () => {},
      dispatchEvent: () => false,
    }),
  })
}

describe('WorkingIndicator', () => {
  afterEach(() => {
    mockMotion(false)
  })

  it('shows one status line and does not put the ticking seconds in the live region', () => {
    mockMotion(false)
    render(<WorkingIndicator label="正在想" active elapsedSec={8} />)
    const line = screen.getByText('正在想')
    expect(line).toHaveAttribute('aria-live', 'polite')
    expect(line).not.toHaveTextContent('8')
    expect(screen.queryByText('用时 8s')).toBeNull()
    expect(document.querySelector('.whale-grok-status-row')).toHaveClass('is-shimmering')
  })

  it('collapses to a quiet elapsed note once the reply is streaming', () => {
    mockMotion(false)
    const { rerender } = render(<WorkingIndicator label="正在读网页" active elapsedSec={3} />)
    expect(screen.getByText('正在读网页')).toBeTruthy()
    rerender(<WorkingIndicator label="正在读网页" active={false} elapsedSec={3} />)
    expect(screen.queryByText('正在读网页')).toBeNull()
    const elapsed = screen.getByText('用时 3s')
    expect(elapsed).toHaveAttribute('aria-hidden', 'true')
    expect(document.querySelector('[aria-live="polite"]')).toBeNull()
  })

  it('renders nothing after the turn ends', () => {
    render(<WorkingIndicator label="正在想" active={false} elapsedSec={0} />)
    expect(screen.queryByText('正在想')).toBeNull()
    expect(screen.queryByText(/用时/)).toBeNull()
  })

  it('uses a static indicator when reduced motion is requested', () => {
    mockMotion(true)
    render(<WorkingIndicator label="正在查资料" active />)
    const row = document.querySelector('.whale-grok-status-row')
    expect(row).toHaveClass('is-reduced-motion')
    expect(row).not.toHaveClass('is-shimmering')
    expect(screen.getByText('正在查资料')).toBeTruthy()
  })

  it('keeps the reduced-motion rules next to the status and milestone styles', () => {
    const css = readFileSync(join(process.cwd(), 'src/screens/WhaleChatScreen.css'), 'utf8')
    expect(css).toMatch(/@media \(prefers-reduced-motion: reduce\)/)
    expect(css).toContain('.whale-grok-status-row.is-reduced-motion')
    expect(css).toContain('.whale-progress.is-live::before')
    expect(css).toContain('.whale-work-elapsed')
  })

  it('keeps the live region and character mounted across all signals', () => {
    const { container, rerender } = render(<WorkingIndicator active label="正在想" />)
    const line = screen.getByText('正在想')
    const character = container.querySelector('.whale-procedural-bot')
    const modes = new Set()
    for (const label of WORK_PHRASES) {
      rerender(<WorkingIndicator active label={label} />)
      expect(screen.getByText(label)).toBe(line)
      expect(container.querySelector('.whale-procedural-bot')).toBe(character)
      expect(container.querySelector('.work-signal')).toHaveAttribute('aria-hidden', 'true')
      modes.add(container.querySelector('[data-work]')?.getAttribute('data-work'))
    }
    expect(modes.size).toBe(WORK_PHRASES.length)
  })

  it('handles category-only events and lets cancellation supersede approval', () => {
    expect(workStatusLabel({ phase: 'phone' })).toBe('正在看屏幕')
    expect(workStatusLabel({ phase: 'worker' })).toBe('正在安排后台')
    expect(workStatusLabel({ phase: 'file' })).toBe('正在写东西')
    expect(workStatusLabel({ phase: 'cancelling', approvalPending: true })).toBe('正在停下来')
    expect(workStatusLabel({ phase: '', tool: 'whale_web_search' })).toBe('正在查资料')
  })
})
