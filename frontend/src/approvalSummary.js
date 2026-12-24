import { statusLabel } from './status.js'

const status = value => {
  if (value==='running' || value==='inprogress') return 'In progress'
  const label = statusLabel(value) || 'Unknown'
  return label[0].toUpperCase() + label.slice(1)
}
const percent = value => value==null ? 'Unmeasured' : `${value}%`
const brief = text => {
  const line = (text || '').trim().replace(/\s+/g,' ')
  return line.length>96 ? line.slice(0,95).replace(/[\uD800-\uDBFF]$/,'')+'…' : line
}

// Show the first actual change even when two long plans start with the same paragraph.
function planChange(before, after) {
  if (before==null) return `New plan: ${brief(after)}`
  if (before===after) return 'Plan unchanged'
  let i=0
  while (before[i]===after[i]) i++
  if (/^[\uDC00-\uDFFF]$/.test(before[i])) i--
  const start=Math.max(0,i-18)
  const excerpt = text => (start ? '…' : '') + text.slice(start,i+48).replace(/^[\uDC00-\uDFFF]|[\uD800-\uDBFF]$/g,'').replace(/\s+/g,' ') + (text.length>i+48 ? '…' : '')
  const from=excerpt(before), to=excerpt(after)
  return from===to ? 'Plan formatting changed. Compare both versions in Details.' : `Plan: “${from}” → “${to}”`
}

// Display only. The server remains the authority on whether a decision may proceed.
export function describeApproval(p) {
  const {operation:op,args:a} = p
  const title = p.currentTitle || a.currentTitle
  const job = `job #${a.id}${title ? ' — '+title : ''}`
  const idea = `idea #${a.ideaId} — ${brief(a.text)}`
  const running = ['inprogress','running'].includes(a.status)
  const next = p.resultStatus || a.status
  const transition = p.currentStatus ? `${status(p.currentStatus)} → ${status(next)}` : `New status: ${status(next)}`
  const update = 'Work permissions stay the same.'
  const revoked = 'Revokes approval to work on this job.'
  const result = (type,action,change,impact,extra) => ({types:extra ? [type,extra] : [type],action,change,impact})
  const note = a.kind === 'task_idea' ? 'task idea' : a.kind || op.slice(4)
  switch(op) {
    case 'create_project':
      return result('Create',`Create project “${a.name}”`,'','Adds a project. This tab stays here.')
    case 'create_job':
      return running ? result('Create',`Create and start job — ${a.title}`,'In progress','Allows work to begin immediately.','Start')
        : result('Create',`Create job — ${a.title}`,status(a.status==='blocked' ? 'inprogress' : a.status || 'planned'),'Creates the job without granting work permission.')
    case 'edit_job': {
      const changes = []
      if (a.title) changes.push(title ? `Title: ${title} → ${a.title}` : `New title: ${a.title}`)
      if (a.plan) changes.push(planChange(p.currentPlan,a.plan))
      const keep = p.authorized && p.keepsExecution
      return result('Edit',a.title ? `Edit job #${a.id}` : `Edit ${job}`,changes.join(' · '),
        keep ? 'Auto is on. This job stays approved and running.' : p.authorized ? revoked : 'Saves the changes. Work needs separate approval.',
        p.authorized && !keep && 'Permissions')
    }
    case 'update_job_status':
      if (running && ['running','inprogress'].includes(p.currentStatus)) return result('Permissions',`Authorize work on ${job}`,
        p.authorized ? 'Renew work permission' : 'Work permission: Off → On','Allows work to continue. The job stays in progress.','Start')
      if (running) return result('Start',`Start ${job}`,transition,'Allows work to begin.')
      if (p.uncoveredBlockerIds?.length) return result('Edit',`Mark ${job} done`,`${status(p.currentStatus)} → Done`,'Done unavailable until the open blockers are covered.')
      if (a.status==='blocked' && next==='inprogress') return result('Edit',`Change status of ${job}`,transition,'No open blocker. The job will be in progress. '+update)
      return result('Edit',`Change status of ${job}`,transition,p.authorized ? revoked : 'Changes the status without granting work permission.',p.authorized && 'Permissions')
    case 'set_job_progress':
      return result('Update',`Publish progress for ${job}`,`${percent(p.currentPercent)} → ${percent(a.percent)} · ${brief(a.counted)}`,update)
    case 'report_job_activity':
      return result('Update',`Publish activity for ${job}`,brief(a.completed || a.step),update)
    case 'add_gap':
      return result('Update',`Record a gap for ${job}`,`${a.importance} · ${brief(a.text)}`,'Adds an open gap to the progress estimate. '+update)
    case 'import_gap':
      return result('Update',`Import GAP: note #${a.sourceNote} from ${job}`,`Medium · ${brief(a.text)}`,
        'Keeps the note and adds one open gap to the estimate. '+update)
    case 'decide_gap': {
      const target = `gap #${a.gapId} on ${job}`
      const detail = `${a.importance} · ${brief(a.text)}`
      if (a.decision==='moved') return result('Create',`Turn ${target} into a Planned job`,detail,
        'Closes the gap and creates one linked job. Starting it takes a separate request.')
      const verb = {resolved:'Resolve',accepted:'Accept',dropped:'Drop'}[a.decision]
      return result('Update',`${verb} ${target}`,detail,'Closes the gap and removes its penalty. '+update)
    }
    case 'delete_job':
      return result('Delete',`Delete ${job}`,'',p.authorized ? 'Removes the job and revokes permission to work on it.' : 'Removes the job. You can undo this in History.',p.authorized && 'Permissions')
    case 'add_idea':
      return result('Create',`Add idea — ${brief(a.text)}`,'','Adds an idea to this project. No job starts.')
    case 'delete_idea':
      return result('Delete',`Delete ${idea}`,`${status(a.state)} → Deleted`,'Moves the idea to Deleted. You can undo this.')
    case 'archive_idea':
      return result('Edit',`Archive ${idea}`,`${status(a.state)} → Archived`,'Removes it from the active list. You can restore it.')
    case 'restore_idea':
      return result('Edit',`Restore ${idea}`,`${status(a.state)} → Active`,'Returns the idea to the active list.')
    case 'update_workaround':
      return result('Edit',`Change workaround #${a.workaroundId} on ${job}`,`${p.currentOutcome || 'Unrated'} → ${a.outcome}`,
        p.currentStatus==='done' && next==='blocked' ? 'Reopens the job as Blocked.' : 'Updates the recorded outcome. '+update)
    case 'resolve_blocker':
      return result('Edit',`Resolve blocker #${a.blockerId} on ${job}`,`Open → Resolved · ${brief(a.resolution)}`,
        p.currentStatus==='blocked' && next==='inprogress' ? 'Returns the job to In progress without authorizing work.' : 'Closes this blocker. '+update)
    case 'add_workaround': case 'add_blocker': case 'add_job_note':
      return result('Update',`Add ${note} to ${job}`,`${a.blockerId ? `Blocker #${a.blockerId} · ${a.outcome} · ` : ''}${brief(a.text)}`,
        note==='blocker' && p.currentStatus==='done' ? 'Reopens the job as Blocked.' : 'Adds a job note. '+update)
    case 'retired': case 'move_job':
      return result('Edit',op==='retired' ? 'Retired action' : `Move ${job}`,a.destination,'This request can only be rejected.')
    default:
      return result('Edit',a.id ? `Review ${job}` : 'Review project request',op,'Check the details before deciding.')
  }
}
