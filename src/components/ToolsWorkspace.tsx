import { useState } from 'react'
import { Blocks, BookOpen, Compass, FolderOpen, ListChecks, type LucideIcon } from 'lucide-react'
import { PageHeader } from '../personal/PageHeader'
import { GuideSetup } from '../personal/GuideSetup'
import { Sheet } from '../personal/Sheet'
import { AuthoredTools } from './AuthoredTools'
import { runtimeBridge } from '../platform/native'
import { useLanguage } from '../i18n'
import type { ChatRequest } from '../personal/daybook'
import type { AppView } from '../ui/appNavigation'

export function ToolsWorkspace({ plugins, back, navigate, chat }: {
  back?: () => void; plugins: () => void; navigate: (view: AppView) => void; chat: (request: ChatRequest) => void
}) {
  const en = useLanguage() === 'en'
  const [guide, setGuide] = useState(false)
  const guideTitle = en ? 'On screen' : '随行控屏'
  const tools: [LucideIcon, string, () => void][] = [
    [Compass, guideTitle, () => setGuide(true)],
    [ListChecks, en ? 'Running tasks' : '后台任务', () => navigate('assistant-workers')],
    [BookOpen, en ? 'Library' : '记忆资料', () => navigate('assistant-memory')],
    [FolderOpen, en ? 'Files' : '文件', () => navigate('files')],
  ]
  return <section className="screen tools-workspace">
    <PageHeader title={en ? 'Tools' : '工具'} back={back}>
      <button type="button" onClick={plugins}><Blocks size={18}/>{en ? 'Plugins' : '插件管理'}</button>
    </PageHeader>
    <div className="tools-launch" role="group" aria-label={en ? 'Built-in tools' : '常用工具'}>
      {tools.map(([Icon, label, action]) =>
        <button key={label} type="button" onClick={action}><Icon size={21}/>{label}</button>)}
    </div>
    <AuthoredTools bridge={runtimeBridge} create compose={draft => chat({ draft })} />
    {guide && <Sheet title={guideTitle} onClose={() => setGuide(false)}>
      <GuideSetup bridge={runtimeBridge} onClose={() => setGuide(false)} onNavigate={navigate}/>
    </Sheet>}
  </section>
}
