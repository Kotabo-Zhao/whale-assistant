import { ChevronRight, Blocks } from 'lucide-react'
import { PageHeader } from '../personal/PageHeader'
import { AuthoredTools } from './AuthoredTools'
import { runtimeBridge } from '../platform/native'
import { t } from '../i18n'

export function ToolsWorkspace({ plugins, back }: { back?: () => void; plugins: () => void }) {
  return <section className="screen tools-workspace">
    <PageHeader title={t('工坊')} back={back}/>
    <AuthoredTools bridge={runtimeBridge} create />
    <button className="tools-plugin-link" type="button" onClick={plugins}>
      <Blocks size={22} aria-hidden="true" /><span><strong>{t('插件管理')}</strong></span><ChevronRight size={18} />
    </button>
  </section>
}
