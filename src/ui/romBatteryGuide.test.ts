import { describe, expect, it } from 'vitest'
import { detectRomBrand, shouldShowKillHint } from './romBatteryGuide'

describe('rom battery guidance', () => {
  it('names the vendor without dropping the shared checklist', () => {
    expect(detectRomBrand('Xiaomi')).toBe('小米 / HyperOS')
    expect(detectRomBrand('samsung')).toBe('三星')
    expect(detectRomBrand('Google')).toBe('')
  })

  it('shows the kill hint once', () => {
    expect(shouldShowKillHint(2, false)).toBe(true)
    expect(shouldShowKillHint(2, true)).toBe(false)
    expect(shouldShowKillHint(1, false)).toBe(false)
  })
})
