import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './styles.css'
import './whale-design.css'
import { App } from './App'
import { AppErrorBoundary } from './components/AppErrorBoundary'
import { initializeAppearance } from './theme'
import { applyCard, readCard } from './appearance'
// Studio V2 视觉系统与动效表放在 App 之后引入，确保在 Vite 打包产物中位于所有页面/组件样式表之后，
// 从而拥有最高级联权威，彻底覆盖对话页、伴侣工作台、工坊、设置与全部子页。
import './whale-studio-v2.css'
import './whale-stitch-themes.css'
import './whale-motion.css'
import "./theme-finish.css"
import './personal/tide.css'
import './personal/everyday.css'
import './personal/surfaces.css'
import './personal/welcome.css'
import './personal/account.css'

const root = document.getElementById('root')

if (root === null) {
  throw new Error('应用根节点不存在')
}

// 首帧脚本负责明暗主题；模块加载后补落已保存的强调色，确保不进入设置页也能保持自定义外观。
void initializeAppearance()
applyCard(readCard())

// 顶层错误边界从 main.tsx 抽到了 components/AppErrorBoundary.tsx：
// 它现在带「导出诊断日志」入口，且文案走 i18n，需要独立的测试文件覆盖。
createRoot(root).render(
  <StrictMode>
    <AppErrorBoundary><App /></AppErrorBoundary>
  </StrictMode>,
)
