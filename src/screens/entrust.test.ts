import { describe, expect, it } from 'vitest'
import { entrustChip } from './entrust'

describe('托付', () => {
  it('keeps internal identifiers out of visible choices', () => {
    expect(entrustChip('done|0123abcd|产品评审')).toEqual({ label:'完成 · 产品评审', command:'done 0123abcd' })
    expect(entrustChip('done|other|产品评审')).toBeNull()
  })
})
