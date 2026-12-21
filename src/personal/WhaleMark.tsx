import { eveningIcon, mascotIcon, portrait } from './character'

export function WhaleMark({ size = 32, bedtime = false }: { size?: number; bedtime?: boolean }) {
  return <img className="tide-mark" src={bedtime ? eveningIcon : mascotIcon} alt="" width={size} height={size} draggable="false"/>
}

export function WhaleCompanion({ onClick, label, cheerful }: {
  onClick: () => void; label: string; cheerful?: boolean
}) {
  return <button className="tide-companion" onClick={onClick} aria-label={label} type="button">
    <img src={portrait(cheerful)} alt="" draggable="false" loading="eager" decoding="async"/>
  </button>
}
