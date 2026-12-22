export const nicknameKey = 'whale.personal.name.v1'
export function readName() {
  try { return localStorage.getItem(nicknameKey)?.trim().slice(0, 14) ?? '' } catch { return '' }
}
