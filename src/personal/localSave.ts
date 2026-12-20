import { Capacitor } from '@capacitor/core'
import type { RuntimeBridge } from '../platform/types'

/** Keep writes single-shot. A lost reply can mean that the first attempt succeeded. */
export async function saveLocal(bridge: RuntimeBridge, request: Record<string, unknown>, receipt: string, en: boolean) {
  try {
    const result = await bridge.companionDashboard(request)
    if (request.operation === 'knowledgeAdd' && result.ok === false) {
      return { ok: false, text: en ? 'Already in your library.' : '这段文字已经在资料库里了。' }
    }
    if (result.ok !== true) throw new Error()
    return {
      ok: true,
      text: Capacitor.isNativePlatform() ? receipt : (en ? 'Saved in this preview until reload.' : '仅在这次预览中保存，刷新页面即清除。'),
    }
  } catch {
    return { ok: false, text: en ? 'Check the latest entry before trying again.' : '没能确认保存结果，请先核对最新记录。' }
  }
}
