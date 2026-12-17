export function statusLabel(status) {
  if (status==='backlog') return 'Backlog'
  if (status==='paused') return 'On pause'
  return status==='running' ? 'inprogress' : status
}
