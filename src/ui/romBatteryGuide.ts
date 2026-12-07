/** 设置页在已有厂商步骤之前，点出这台手机更可能对上的那一条。不新增权限。 */
export function detectRomBrand(manufacturer: string): string {
  const value = manufacturer.trim().toLowerCase()
  if (value.includes('xiaomi') || value.includes('redmi') || value.includes('poco')) return '小米 / HyperOS'
  if (value.includes('oppo') || value.includes('realme') || value.includes('oneplus')) return 'OPPO / ColorOS'
  if (value.includes('vivo') || value.includes('iqoo')) return 'vivo / OriginOS'
  if (value.includes('honor')) return '荣耀'
  if (value.includes('huawei')) return '华为'
  if (value.includes('samsung')) return '三星'
  return ''
}

/** 连续被系统清掉才提示一次，避免每次回到应用都再响一声。 */
export function shouldShowKillHint(consecutiveKills: number, alreadyShown: boolean): boolean {
  return consecutiveKills >= 2 && !alreadyShown
}
