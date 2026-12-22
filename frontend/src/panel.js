// null is a bare URL. A malformed or ambiguous ID must never select the default.
export function projectFromUrl(href) {
  const ids = new URL(href).searchParams.getAll('projectId')
  if (!ids.length) return null
  const id = Number(ids[0])
  return ids.length===1 && /^[1-9]\d*$/.test(ids[0]) && Number.isSafeInteger(id) ? id : 0
}

export function projectUrl(id, href = window.location.href) {
  const url = new URL(href)
  url.searchParams.set('projectId', id)
  return url.href
}

// A navigation invalidates both in-flight polls and write callbacks for the old view.
export function createPanel(request, publish, browser) {
  let changing=false, board, loading=false
  let sequence = 0, error = '', offline = false
  let view = 0, project = browser ? projectFromUrl(browser.location.href) : null
  let unavailable = false, projects = [], folders = [], serverProject = null
  function notify() {
    publish({ changing, board, error, offline, unavailable, projects, folders, project, serverProject })
  }

  function navigate(id, mode) {
    if (mode && browser) browser.history[mode](null, '', projectUrl(id, browser.location.href))
    view++
    project = id
    serverProject = null
    board = undefined
    changing = loading = offline = unavailable = false
    error = ''
    notify()
    return refresh(true)
  }

  function open(id) {
    if (!Number.isSafeInteger(id) || id<1 || id===project) return false
    return navigate(id, 'pushState')
  }

  function followHistory() {
    return navigate(projectFromUrl(browser.location.href))
  }

  async function loadProjects(ticket) {
    board = undefined
    serverProject = null
    unavailable = true
    notify()
    const choices = await request('/projects')
    if (ticket!==sequence) return
    projects = choices.projects
    folders = choices.folders
    offline = false
    notify()
  }

  async function refresh(force = false) {
    if ((changing || loading) && !force) return
    const ticket = ++sequence
    loading = true
    try {
      if (project===0) return await loadProjects(ticket)
      // Reconnect with a complete snapshot: a restarted panel can have new fields
      // even when the owner's last saved revision is unchanged.
      const query = new URLSearchParams()
      if (project!==null) query.set('projectId',project)
      if (!force && !offline && board) query.set('since',board.revision)
      let next
      try {
        next = await request('/board' + (query.size ? '?' + query : ''))
      } catch (e) {
        if (ticket!==sequence) return
        if (project && [400,404,409].includes(e.status)) return await loadProjects(ticket)
        throw e
      }
      if (ticket !== sequence) return
      if (next) {
        if (!Number.isSafeInteger(next.projectId) || next.projectId<1) {
          return await loadProjects(ticket)
        }
        if (project!==null && next.projectId!==project) {
          // An older server ignores projectId and has no /projects endpoint.
          // Offer its actual project explicitly. Never show or edit its jobs here.
          if (!next.projects?.some(p=>p.id===next.projectId)) return await loadProjects(ticket)
          board = undefined
          projects = next.projects
          folders = next.folders || []
          serverProject = next.projectId
          unavailable = true
          offline = false
          notify()
          return false
        }
        if (project===null) {
          project = next.projectId
          if (browser) browser.history.replaceState(null,'',projectUrl(project,browser.location.href))
        }
        board = next
        serverProject = null
        projects = next.projects || []
        folders = next.folders || []
        unavailable = false
      }
      offline = false
      notify()
      return !!board
    } catch {
      if (ticket === sequence) { offline = true; notify() }
    } finally {
      if (ticket === sequence) loading = false
    }
  }

  function change(path, fields, projectId) {
    return write(path, fields, projectId, projectId)
  }

  // An Overview gesture is scoped to the displayed job. The tab still owns the
  // pending save, navigation guard and refresh, even when the job is elsewhere.
  async function overviewAction(job, operation, fields, revision, viewer) {
    if (!board || revision!==board.revision || !Number.isSafeInteger(job?.id) || job.id<1 ||
        !board.projects.some(p=>p.id===job.projectId)) return false
    if (operation==='remove_from_overview')
      return change('/overview',{action:'remove',id:job.id,sourceProjectId:job.projectId,revision},viewer)
    if (operation==='send_to_overview')
      return write('/overview',{action:'send',id:job.id,revision},viewer,job.projectId)
    if (!['edit_job','update_job_status','resolve_blocker','update_workaround','move_job','archive_job','restore_job','purge_job'].includes(operation)) return false
    if (operation==='update_job_status' && (job.archived ||
        (fields.status==='done' && (job.status==='done' || job.uncoveredBlockerIds?.length)))) return false
    return write(`/jobs/${job.id}/action`,{...fields,action:operation,revision},viewer,job.projectId)
  }

  async function write(path, fields, viewer, projectId) {
    if (!board || offline || changing || viewer!==board.projectId) return false
    const started = view
    changing=true
    sequence++
    loading=false
    error=''
    notify()
    let ok=false
    try {
      const result = await request(path,'POST',{...fields,projectId})
      if (started!==view) return false
      if (path==='/project' || path==='/project/manage') {
        if (!Number.isSafeInteger(result?.projectId) || result.projectId<1) throw Error('Missing destination')
        if (result.projectId!==project) {
          return await navigate(result.projectId, fields.action==='delete' ? 'replaceState' : 'pushState')
        }
      }
      ok=true
    } catch (e) {
      if (started!==view) return false
      error = path==='/project/folder' ? (e.status===409 ? 'Board changed. Reopen Project folders and review the projects.' : 'Check the folder name and projects before trying again.')
        : path==='/overview' ? (e.status===409 ? 'Overview changed. Review the refreshed list and try again.' : 'Could not save Overview. Check the list before retrying.')
        : path.endsWith('/action') ? (e.status===409 ? 'Board changed. Review the refreshed card and try again.' : 'Could not confirm the job change. Check the card before retrying.')
        : e.status===409 && path==='/ai-permissions' ? 'Permissions or project view changed. Reopen settings to review.'
          : e.status===409 ? 'Project changed. Check which project you’re viewing and try again.'
        : e.status===400 ? 'Check your input. Project names must be unique.'
        : 'Could not confirm this change. Check the board before trying again.'
    }
    await refresh(true)
    if (started!==view) return false
    changing=false
    notify()
    return ok
  }
  return { refresh, change, overviewAction, open, followHistory, dismiss() { error = ''; notify() } }
}

export async function request(path, method = 'GET', body) {
  const r = await fetch('/api' + path, {
    method,
    cache: 'no-store',
    headers: method === 'GET' ? {} : { 'X-Panel-Action': 'panel', 'Content-Type': 'application/json' },
    body: body && JSON.stringify(body),
    signal: AbortSignal.timeout(10000),
  })
  if (!r.ok) throw Object.assign(new Error('HTTP ' + r.status), { status: r.status })
  if (r.status === 204) return null
  if (method === 'POST' && !path.split('?')[0].endsWith('/approve') && !['/project','/project/manage'].includes(path)) { await r.text(); return null }
  return r.json()
}
