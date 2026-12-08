import { describe, expect, it } from 'vitest'
import { orderTranscript } from './transcriptOrder'

describe('orderTranscript', () => {
  it('pins a late agent reply below a user message sent while the agent is still working', () => {
    const ordered = orderTranscript([
      { id: 'u1', role: 'user' },
      { id: 'live', role: 'assistant', open: true },
      { id: 'u2', role: 'user' },
    ])
    expect(ordered.map(item => item.id)).toEqual(['u1', 'u2', 'live'])
  })

  it('keeps multi-segment agent rows together and below the newer user message', () => {
    const ordered = orderTranscript([
      { id: 'u1', role: 'user' },
      { id: 'ack', role: 'assistant', open: true },
      { id: 'progress', role: 'assistant', open: true },
      { id: 'interim', role: 'assistant', open: true },
      { id: 'u2', role: 'user' },
      { id: 'u3', role: 'user' },
      { id: 'final', role: 'assistant', open: true },
    ])
    expect(ordered.map(item => item.id)).toEqual([
      'u1', 'u2', 'u3', 'ack', 'progress', 'interim', 'final',
    ])
  })

  it('does not move an already settled reply above or below a later user message', () => {
    const ordered = orderTranscript([
      { id: 'u1', role: 'user' },
      { id: 'done', role: 'assistant' },
      { id: 'u2', role: 'user' },
      { id: 'live', role: 'assistant', open: true },
    ])
    expect(ordered.map(item => item.id)).toEqual(['u1', 'done', 'u2', 'live'])
  })

  it('keeps user send order when nobody is streaming', () => {
    const ordered = orderTranscript([
      { id: 'u1', role: 'user' },
      { id: 'a1', role: 'assistant' },
      { id: 'u2', role: 'user' },
      { id: 'a2', role: 'assistant' },
    ])
    expect(ordered.map(item => item.id)).toEqual(['u1', 'a1', 'u2', 'a2'])
  })
})
