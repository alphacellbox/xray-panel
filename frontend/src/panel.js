// One in-flight write. Further clicks replace the queued snapshot.
// No stale response can overwrite a newer intent. On failure, show the
// authoritative state and let the user decide whether to reapply.
export function createPanel(request, publish) {
  let changing=false, board, selected = new Set(), saving = false, loading = false
  let sequence = 0, generation = 0, dirty = false, error = '', offline = false
  function notify() {
    publish({ changing, board, selected, saving, error, offline })
  }

  async function refresh(force = false) {
    if (saving || (loading && !force)) return
    const ticket = ++sequence
    loading = true
    try {
      // Reconnect with a complete snapshot: a restarted panel can have new fields
      // even when the owner's last saved revision is unchanged.
      const query = !force && !offline && board ? '?since=' + board.revision : ''
      const next = await request('/board' + query)
      if (ticket !== sequence || saving) return
      offline = false
      if (next) {
        board = next
        selected = new Set(next.jobs.filter(j => j.selected).map(j => j.id))
      }
      notify()
    } catch {
      if (ticket === sequence) { offline = true; notify() }
    } finally {
      if (ticket === sequence) loading = false
    }
  }

  async function choose(ids) {
    if (!board || offline || changing) return
    selected = new Set(ids)
    dirty = true
    generation++
    if (saving) { notify(); return }
    saving = true
    sequence++
    loading = false
    error = ''
    notify()
    try {
      while (dirty) {
        dirty = false
        const click = generation, sent = [...selected]
        const reply = await request('/selection', 'PUT', { ids: sent, version: board.version, projectId:board.projectId })
        const saved = new Set(reply.ids)
        if (saved.size !== sent.length || sent.some(id => !saved.has(id)))
          throw new Error('The saved selection differs.')
        board = { ...board, version: reply.version }
        if (generation === click) selected = new Set(reply.ids)
      }
    } catch (e) {
      dirty = false
      error = e.status === 409
        ? 'Selection changed elsewhere. Review the latest checkboxes before choosing again.'
        : 'Could not confirm your selection. Check the saved choices before asking your AI.'
      selected = new Set(board.jobs.filter(j => j.selected).map(j => j.id))
    } finally {
      saving = false
      notify()
      await refresh(true)
    }
  }
  async function change(path, fields, projectId) {
    if (!board || offline || saving || changing || projectId!==board.projectId) return false
    changing=true
    saving=true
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
      saving=false
      await refresh(true)
      changing=false
      notify()
    }
    return ok
  }
  return { refresh, choose, change, current: () => selected, dismiss() { error = ''; notify() } }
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
