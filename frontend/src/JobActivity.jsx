import { useEffect, useState } from 'react'
import { request } from './panel'
import { freshness, currentPage } from './activityState.js'
import './JobActivity.css'

const failed = kind => kind === 'failure' || kind === 'toolFailure'

function Stamp({ entry, short = false }) {
  if (!entry.updatedAt) return null
  const when = new Date(entry.updatedAt)
  const label = when.toLocaleString(undefined, {month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit'})
  return <time dateTime={entry.updatedAt} title={when.toLocaleString()}>{short ? label : when.toLocaleString()}</time>
}

export function ActivitySummary({ job, now }) {
  const a = job.activity
  const warning = freshness(job, now)
  const running = !job.archived && job.status === 'inprogress'
  // A single compact line is enough for idle cards. Full evidence is in Details.
  if (!running && (!a.step || ['planned','backlog'].includes(a.kind))) return null
  const label = failed(a.kind) ? 'Failed' : a.kind === 'progress' ? 'Progress' : running && a.authorized ? 'Current' : 'Latest'
  return <div className={'work-summary' + (failed(a.kind) ? ' work-failed' : '')}>
    <div><strong>{label}</strong><Stamp entry={a} short/></div>
    {warning && <span className="work-warning">{warning}</span>}
    {a.step && <p>{a.step}</p>}
    {a.next && (running || job.status === 'blocked' || job.status === 'paused') && <p className="work-next"><b>Next</b> {a.next}</p>}
  </div>
}

function Source({ entry }) {
  return <small><Stamp entry={entry}/>{entry.source && ` · ${entry.source}`}
    {entry.requestId && ` · Request #${entry.requestId}`}
    {entry.delayed && <span className="work-warning"> · Delayed · reported {new Date(entry.reportedAt).toLocaleString()}</span>}
  </small>
}

export function PlanEditor({ job, action, busy, editor }) {
  const {draft, setDraft} = editor
  const version = job.activity.planRevision
  if (!draft) return <button className="ghost work-small" disabled={busy}
    onClick={()=>setDraft({base: version, text: job.plan, original:job.plan})}>Edit plan</button>
  const conflict = draft.base !== version
  async function save(e) {
    e.preventDefault()
    if (busy || conflict || !draft.text.trim() || draft.text.trim() === job.plan) return
    if (await action(job.id, 'edit_job', {plan: draft.text.trim(), planRevision: draft.base})) setDraft(null)
  }
  return <form className="work-editor" onSubmit={save}>
    <label>Plan for #{job.id}<textarea rows="5" required disabled={busy} value={draft.text}
      onChange={e=>setDraft({...draft, text:e.target.value})}/></label>
    {conflict && <p className="work-warning" role="alert">The saved plan changed. {draft.text === job.plan
      ? 'Your draft already matches it.' : 'Your draft is still here. Review the latest plan above before continuing.'}
      <button type="button" className="ghost work-small" onClick={()=>setDraft({...draft,base:version})}>I reviewed the change</button></p>}
    {job.activity.authorized && (job.autoMode
      ? <small>Auto is on. Saving keeps this job approved and running.</small>
      : <p className="work-warning">Saving revokes execution approval. Work needs a fresh approval to resume.</p>)}
    <div className="actions">
      <button className="ghost work-small" disabled={busy || conflict || !draft.text.trim() || draft.text.trim()===job.plan}>Save plan</button>
      <button className="ghost work-small" type="button" disabled={busy} onClick={()=>setDraft(null)}>Cancel</button>
    </div>
  </form>
}

const planLabels = {original:'Original plan', earliest:'Earliest recorded plan', undo:'Restored plan'}

function PlanVersion({plan, job, current}) {
  return <div>
    <strong>{planLabels[plan.kind] || 'Revised plan'}</strong>{current && ' · Current'}
    <Source entry={plan}/>
    {plan.title !== job.title && <p>{plan.title}</p>}
    {!current && (plan.plan === job.plan ? <small>Same text as the current plan.</small> : <p>{plan.plan}</p>)}
  </div>
}

function History({job, expanded, remember}) {
  const {id, projectId} = job
  const path = `/jobs/${id}/activity?projectId=${projectId}`
  const [page, setPage] = useState(null)
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(false)
  const [retry, setRetry] = useState(0)
  // Remounted on a new revision. Ignore late responses after switching jobs or closing Details.
  useEffect(()=>{
    let live = true
    request(path).then(data=>{ if (live) setPage(data) })
      .catch(()=>{ if (live) setError('Activity unavailable.') })
    return ()=>{ live=false }
  },[path,retry])
  async function older() {
    setLoading(true)
    try {
      const previous = await request(`${path}&before=${page.before}`)
      if (!currentPage(previous, job)) throw Error('Outdated activity')
      setPage({...page, events:[...page.events,...previous.events],before:previous.before})
      setError('')
    } catch { setError('Could not load older updates.') }
    finally { setLoading(false) }
  }
  if (!page || !currentPage(page,job)) return <div role="status">
    {error || (page?'Activity changed. Refreshing…':'Loading activity…')}
    {(error || page) && <button className="ghost work-small" onClick={()=>{setPage(null);setError('');setRetry(retry+1)}}>Retry</button>}
  </div>
  return <>
    <details className="work-plans" open={expanded.plans} onToggle={e=>remember('plans', e.currentTarget.open)}>
      <summary>Plan history · {page.plans.length}</summary>
      {page.plans.map((plan,index)=><PlanVersion key={plan.revision ?? `unversioned-${index}`}
        plan={plan} job={job} current={index===page.plans.length-1}/>)}
    </details>
    <details className="work-events" open={expanded.events} onToggle={e=>remember('events', e.currentTarget.open)}>
      <summary>Activity &amp; evidence</summary>
      {page.events.length===0 && <p>No activity recorded yet.</p>}
      {page.events.map(entry=><div key={entry.revision} className={failed(entry.kind)?'work-failed':''}>
        <strong>{entry.step}</strong><Source entry={entry}/>
        {entry.completed && <p><b>Completed</b> {entry.completed}</p>}
        {entry.evidence && <p><b>Evidence</b> {entry.evidence}</p>}
        <p><b>Next</b> {entry.next}</p>
      </div>)}
      {error && <span role="alert">{error}</span>}
      {page.before && <button className="ghost work-small" disabled={loading} onClick={older}>Older updates</button>}
    </details>
  </>
}

export function ActivityDetails({job,action,busy,editor,zoomed=false}) {
  const {revision,planRevision}=job.activity
  const [expanded, setExpanded]=useState({plans:zoomed,events:zoomed})
  const remember=(key,value)=>setExpanded(prev=>prev[key]===value ? prev : {...prev,[key]:value})
  return <div className="work-details">
    {!zoomed && !job.archived && <PlanEditor job={job} action={action} busy={busy} editor={editor}/>}
    <History key={`${job.projectId}/${job.id}/${revision}/${planRevision}`} job={job} expanded={expanded} remember={remember}/>
  </div>
}

export function ArchivedActivity({job, now, editor}) {
  const [open,setOpen]=useState(false)
  return <>
    <ActivitySummary job={job} now={now}/>
    {editor.draft && <span className="work-warning">Unsaved draft · restore to edit</span>}
    <details className="work-details" onToggle={e=>setOpen(e.currentTarget.open)}>
      <summary>Plan and activity</summary>
      {open && <ActivityDetails job={job}/>}
    </details>
  </>
}
