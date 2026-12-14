// Vue Router creates a new history entry for a new link opening. Keep the marker on that entry
// so refreshing, going back, or switching accounts cannot renew its footprint.
export function isNewDetailOpening(path: string) {
  if (window.history.state?.footprintOpened === path) return false
  window.history.replaceState({ ...window.history.state, footprintOpened: path }, '')
  return true
}
