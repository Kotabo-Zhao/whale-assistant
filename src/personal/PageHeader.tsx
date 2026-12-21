import type { ReactNode } from 'react'
import { ArrowLeft } from 'lucide-react'
import { useLanguage } from '../i18n'

/** One title and one exit for pushed pages, independent of the selected theme. */
export function PageHeader({ title, back, backLabel, id, children }: {
  title: string; back?: () => void; backLabel?: string; id?: string; children?: ReactNode
}) {
  const en = useLanguage() === 'en'
  return <header className="tide-title-row">
    {back && <button type="button" aria-label={backLabel ?? (en ? 'Back' : '返回')} onClick={back}><ArrowLeft size={21}/></button>}
    <h1 id={id}>{title}</h1>
    {children}
  </header>
}
