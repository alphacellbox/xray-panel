// Ignore polls that started before a write or a newer refresh.
export function createPanel(request, publish) {
  let changing=false, board, loading=false
  let sequence = 0, error = '', offline = false
  function notify() {
    publish({ changing, board, error, offline })
  }

  async function refresh(force = false) {
    if ((changing || loading) && !force) return
    const ticket = ++sequence
    loading = true
    try {
      // Reconnect with a complete snapshot: a restarted panel can have new fields
      // even when the owner's last saved revision is unchanged.
      const query = !force && !offline && board ? '?since=' + board.revision : ''
      const next = await request('/board' + query)
      if (ticket !== sequence) return
      offline = false
      if (next) board = next
      notify()
    } catch {
      if (ticket === sequence) { offline = true; notify() }
    } finally {
      if (ticket === sequence) loading = false
    }
  }

  async function change(path, fields, projectId) {
    if (!board || offline || changing || projectId!==board.projectId) return false
    changing=true
    sequence++
    loading=false
    error=''
    notify()
    let ok=false
    try {
      await request(path,'POST',{...fields,projectId})
      ok=true
    } catch (e) {
      error = path==='/project/folder' ? (e.status===409 ? 'Board changed. Reopen Project folders and review the projects.' : 'Check the folder name and projects before trying again.')
        : path.endsWith('/action') ? (e.status===409 ? 'Board changed. Review the refreshed card and try again.' : 'Could not confirm the job change. Check the card before retrying.')
        : e.status===409 && path==='/ai-permissions' ? 'Permissions or project view changed. Reopen settings to review.'
          : e.status===409 ? 'Project changed. Check which project you’re viewing and try again.'
        : e.status===400 ? 'Check your input. Project names must be unique.'
        : 'Could not confirm this change. Check the board before trying again.'
    } finally {
      await refresh(true)
      changing=false
      notify()
    }
    return ok
  }
  return { refresh, change, dismiss() { error = ''; notify() } }
}

export async function request(path, method = 'GET', body) {
  const r = await fetch('http://127.0.0.1:8090/api' + path, {
    method,
    cache: 'no-store',
    headers: method === 'GET' ? {} : { 'X-Panel-Action': 'panel', 'Content-Type': 'application/json' },
    body: body && JSON.stringify(body),
    signal: AbortSignal.timeout(10000),
  })
  if (!r.ok) throw Object.assign(new Error('HTTP ' + r.status), { status: r.status })
  if (r.status === 204) return null
  if (method === 'POST' && !path.split('?')[0].endsWith('/approve')) { await r.text(); return null }
  return r.json()
}
