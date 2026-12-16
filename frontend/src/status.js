export function statusLabel(status) {
  if (status==='paused') return 'On pause'
  return status==='running' ? 'inprogress' : status
}
