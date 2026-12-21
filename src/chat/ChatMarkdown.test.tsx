import { expect, it } from 'vitest'
import { render, waitFor } from '@testing-library/react'
import { ChatMarkdown } from './ChatMarkdown'

it('renders tables and escaped code with the formula engine unloaded', () => {
  const { container } = render(<ChatMarkdown className="answer" text={'| word | count |\n| --- | --- |\n| adapt | 7 |\n\n```html\n<img src=x>\n```'}/>)
  expect(container.querySelector('table td')?.textContent).toBe('adapt')
  expect(container.querySelector('code')?.textContent).toContain('<img src=x>')
  expect(container.querySelector('img')).toBeNull()
  expect(container.querySelector('.whale-code-copy-btn')).toBeTruthy()
})

it('loads formulas on demand and does not replace unrelated message nodes', async () => {
  const body = (problem: string) => <><ChatMarkdown text="A short reply" className="one"/><ChatMarkdown text={problem} className="two"/></>
  const { container, rerender } = render(body('Next'))
  const first = container.querySelector('.one p')
  rerender(body('Solve $x^2=9$'))
  await waitFor(() => expect(container.querySelector('.two .katex')).toBeTruthy())
  expect(container.querySelector('.one p')).toBe(first)
})
