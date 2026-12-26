/**
 * Share one preference snapshot while a screen is mounted. Reads outside the
 * subscription lifetime still see the latest storage, including a cold start.
 */
export function observedPreference<T>(read: () => T, watch: (refresh: () => void) => () => void) {
  const listeners = new Set<() => void>()
  let stop: (() => void) | undefined
  let snapshot: T
  const refresh = () => {
    snapshot = read()
    for (const listener of [...listeners]) listener()
  }
  const subscribe = (listener: () => void) => {
    listeners.add(listener)
    if (!stop) {
      stop = watch(refresh)
      // A setting can change between the first render and React subscribing.
      snapshot = read()
    }
    return () => {
      listeners.delete(listener)
      if (listeners.size === 0) {
        stop?.()
        stop = undefined
      }
    }
  }
  return { subscribe, current: () => stop ? snapshot : read() }
}
