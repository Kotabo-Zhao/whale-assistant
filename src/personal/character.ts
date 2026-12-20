import original from '../assets/whale-chan-avatar.png'

declare const __WHALE_COMMUNITY_ART__: boolean

/** Artwork and license are packaged together. See community/whale-art/NOTICE.md. */
export const community = typeof __WHALE_COMMUNITY_ART__ === 'boolean' && __WHALE_COMMUNITY_ART__
export const mascotIcon = community ? './whale-art/delighted.webp' : original
export const eveningIcon = community ? './whale-art/sleepy.webp' : original
export const portrait = (cheerful?: boolean) => community
  ? (cheerful ? './whale-art/whale-cheerful.webp' : './whale-art/maid-left.webp')
  : original
