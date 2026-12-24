import { statusLabel } from './status'
import { Progress } from './Gaps'
import { ActivitySummary, ActivityDetails, ArchivedActivity } from './JobActivity.jsx'
import { useRef, useState } from 'react';
import './JobCard.css';

const noteLabels = {
  blocker: 'Blocker', workaround: 'Workaround',
  completion: 'Completion report', discovery: 'Discovery',
};

function dateText(value) {
  if (!value) return '';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleDateString(undefined, { month: 'short', day: 'numeric', year: 'numeric' });
}

function Blocker({note,attempts,job,action,busy,editor}) {
  const resolution=editor.resolution(note.id)
  const setResolution=value=>editor.setResolution(note.id,value)
  async function resolve(e) {
    e.preventDefault()
    if(resolution.trim() && await action(job.id,'resolve_blocker',{blockerId:note.id,resolution:resolution.trim()})){
      setResolution(null)
    }
  }
  return <li className="problem" data-blocker={note.id}>
    <div className="blocker-title"><strong>B-{String(note.id).padStart(2,'0')}</strong> — {note.text}</div>
    {job.notes.filter(n=>n.kind==='discovery' && n.blockerId===note.id).map(n=>
      <p key={n.id}>Evidence #{n.id}: {n.text}</p>)}
    <div className="blocker-state">
      <strong className={note.resolvedAt?'was-open':'open'}>{note.resolvedAt?'Opened':'Open'}</strong> · Job #{job.id}
      {note.createdAt && <small> · {dateText(note.createdAt)}</small>}
    </div>
    {attempts.map(w=><div key={w.id} className={'attempt '+(w.outcome || 'unknown')}>
      <span className="attempt-dot" aria-hidden="true"/>
      <div className="attempt-text">
        <strong>W-{String(w.id).padStart(2,'0')}</strong> — {w.text} · <span>{w.outcome ? w.outcome[0].toUpperCase()+w.outcome.slice(1) : 'Outcome not recorded'}</span>
      </div>
      {!!w.previousOutcomes?.length && <small className="outcome-trail">Previously {w.previousOutcomes.join(' → ')}</small>}
      <div className="problem-head">
        <small>{dateText(w.createdAt)}</small>
        {!job.archived && <select aria-label={'Outcome for W-'+w.id} className={w.outcome || ''} value={w.outcome || ''} disabled={busy}
          onChange={e=>action(job.id,'update_workaround',{workaroundId:w.id,outcome:e.target.value})}>
          {!w.outcome && <option value="" disabled>Outcome not recorded</option>}
          <option value="failed">Failed</option><option value="partial">Partial</option><option value="successful">Successful</option>
        </select>}
      </div>
    </div>)}
    {note.resolvedAt ? <div className="resolution">
        <span className="attempt-dot" aria-hidden="true"/>
        <strong>Resolved</strong> · {dateText(note.resolvedAt)}
        <p>{note.resolution}</p>
      </div>
      : job.archived ? null : resolution != null ? <form onSubmit={resolve}>
        <textarea aria-label="Resolution" placeholder="How was this resolved?" required value={resolution} onChange={e=>setResolution(e.target.value)}/>
        <button className="ghost" disabled={busy||!resolution.trim()}>Resolve</button>
        <button type="button" className="ghost" onClick={()=>setResolution(null)}>Cancel</button>
      </form> : <button className="ghost" disabled={busy} onClick={()=>setResolution('')}>Mark resolved</button>}
  </li>
}

const controls = 'a, button, input, textarea, select, label, form, summary, [contenteditable], [role="button"], [role="menu"]'

export function JobArticle({job, openMove, openZoom, draggable, ...props}) {
  const gesture=useRef(null)
  function start(e) {
    const control=!!e.target.closest(controls)
    gesture.current={x:e.clientX,y:e.clientY,ignore:control || e.button!==0}
    // Native dragging wins over text selection. Leave prose and controls to the browser.
    e.currentTarget.draggable=!!draggable && !control && !e.target.closest('p, .job-card__details, .job-progress, .work-summary, .job-card__meta')
  }
  function zoom(e) {
    if(!openZoom || e.defaultPrevented || e.target.closest(controls))return
    const start=gesture.current
    if(e.detail && start && (start.ignore || Math.hypot(e.clientX-start.x,e.clientY-start.y)>5))return
    const text=window.getSelection()
    if(text && !text.isCollapsed && text.containsNode(e.currentTarget,true))return
    openZoom(job,e.currentTarget)
  }
  function show(e) {
    if (!openMove || e.target.closest('input, textarea, select, [contenteditable]')) return
    openMove(job, e)
  }
  function shortcut(e) {
    if (e.key === 'ContextMenu' || (e.shiftKey && e.key === 'F10')) show(e)
    if (openZoom && e.target===e.currentTarget && (e.key==='Enter' || e.key===' ')) {
      e.preventDefault()
      if(!e.repeat)openZoom(job,e.currentTarget)
    }
  }
  return <article {...props} data-job={openZoom ? job.id : undefined} aria-label={job.title}
    tabIndex={openZoom || openMove ? 0 : undefined} aria-haspopup={openZoom ? 'dialog' : openMove ? 'menu' : undefined}
    aria-keyshortcuts={openMove ? 'Shift+F10' : undefined} onKeyDown={shortcut} onContextMenu={show}
    draggable={draggable} onPointerDownCapture={openZoom && start} onClick={openZoom && zoom}
    onDragStartCapture={()=>{if(gesture.current)gesture.current.ignore=true}}/>
}

function ZoomButton({job,openZoom}) {
  return <button type="button" className="job-card__zoom" title="Zoom in" aria-label={`Zoom in on job #${job.id}`}
    aria-haspopup="dialog" onClick={e=>openZoom(job,e.currentTarget)}>
    <svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true">
      <circle cx="10" cy="10" r="7"/><path d="m15 15 6 6M7 10h6m-3-3v6"/>
    </svg>
  </button>
}

export function ParkJob({job,busy,action}) {
  const parked=job.status==='backlog'
  if(job.archived || (!parked && job.status!=='planned'))return null
  return <button type="button" className="ghost park-job" disabled={busy}
    onClick={()=>action(job.id,'update_job_status',{status:parked?'planned':'backlog'})}>
    {parked?'Move to Planned':'Move to Backlog'}
  </button>
}

export function OverviewControls({job,busy,action}) {
  const canFinish=!job.archived && job.status!=='done'
  const blockers=job.uncoveredBlockerIds
  return <div className="overview-controls">
    {job.sent && <small>Sent individually</small>}
    {canFinish && !!blockers.length && <p>Resolve or add a Partial or Successful workaround for {blockers.map(id=>`B-${String(id).padStart(2,'0')}`).join(', ')} before marking Done.</p>}
    <div className="actions">
      {canFinish && <button type="button" className="ghost mark-done" disabled={busy || !!blockers.length}
        onClick={()=>action(job.id,'update_job_status',{status:'done'})}>Mark Done</button>}
      <button type="button" className="ghost" disabled={busy} onClick={()=>action(job.id,'remove_from_overview')}>Remove from Overview</button>
    </div>
  </div>
}

export function JobControls({job,action,busy,openMove}) {
  function remove(){
    if(window.confirm(`Delete #${job.id} “${job.title}” permanently?\nIts notes, requests and job history will be deleted. This cannot be undone.`))
      action(job.id,'purge_job',{confirmTitle:job.title})
  }
  function archive(){
    if(window.confirm(`Archive “${job.title}”? You can restore it later. Pending changes for this job will be declined.`))
      action(job.id,'archive_job',{})
  }
  return <div className="actions job-controls">
    {job.sentToOverview!==undefined && <button type="button" className="ghost" disabled={busy || job.sentToOverview}
      onClick={()=>action(job.id,'send_to_overview')}>{job.sentToOverview?'Sent to Overview':'Send to Overview'}</button>}
    {openMove && <button type="button" className="ghost move-job" disabled={busy} aria-haspopup="menu"
      onClick={e=>openMove(job,e)}>Move to project</button>}
    {job.archived
      ? <button className="ghost" disabled={busy} onClick={()=>action(job.id,'restore_job',{})}>Restore to {statusLabel(job.status)}</button>
      : <button className="ghost" disabled={busy} onClick={archive}>Archive</button>}
    <button className="ghost purge" disabled={busy} onClick={remove}>Delete permanently</button>
  </div>
}

export function JobIdeas({job}) {
  const ideas=(job.notes ?? []).filter(note=>note.kind==='task_idea')
  return <section aria-label="Ideas" className="job-ideas">
    <h4 className="job-card__note-kind job-card__note-kind--idea">Ideas · {ideas.length}</h4>
    {ideas.length ? <ul className="job-card__notes">{ideas.map(idea=><li key={idea.id}>
      <div className="job-card__note-head"><span className="job-card__note-kind job-card__note-kind--idea">#{idea.id}</span>
        {idea.createdAt && <time>{dateText(idea.createdAt)}</time>}</div>
      <p>{idea.text}</p>
    </li>)}</ul> : <p className="job-card__empty">No ideas yet.</p>}
  </section>
}

function groupNotes(notes=[]) {
  const blockers=notes.filter(n=>n.kind==='blocker')
  const attempts=notes.filter(n=>n.kind==='workaround')
  const other=notes.filter(n=>n.kind!=='task_idea' && n.kind!=='blocker' && !(['workaround','discovery'].includes(n.kind) && blockers.some(b=>b.id===n.blockerId)))
  return {blockers,attempts,other}
}

export function JobNotes({job,action,busy,editor}) {
  const {blockers,attempts,other}=groupNotes(job.notes)
  return <>
    {!!blockers.length && <ul className="job-card__notes blocker-tree">
      {blockers.map(note=><Blocker key={note.id} note={note} job={job} editor={editor}
        attempts={attempts.filter(w=>w.blockerId===note.id)} action={action} busy={busy}/>)}
    </ul>}
    {other.length ? <ul className="job-card__notes">{other.map((note) => <li key={note.id}>
      <div className="job-card__note-head"><span className={`job-card__note-kind job-card__note-kind--${note.kind}`}>#{note.id} · {noteLabels[note.kind] || note.kind}</span>{note.createdAt && <time>{dateText(note.createdAt)}</time>}</div>
      <p>{note.text}</p>{note.blockerId && <small>Blocker · {note.blockerId}</small>}
    </li>)}</ul> : !blockers.length && <p className="job-card__empty">No notes yet.</p>}
  </>
}

export default function JobCard({ job, editor, action, busy, onDragStart, onDragEnd, now, canArchive, openMove, openZoom, overview }) {
  const parked = job.status==='backlog'
  const [expanded, setExpanded] = useState(!!editor.draft);
  const article={job,openMove,openZoom,'data-status':overview ? job.status : undefined,
    className:`job-card ${job.archived?'archived-card':'job-card--board'}${overview?' overview-card':''}`}
  const project=overview && <span className="overview-project">{job.projectName}</span>
  const overviewControls=overview && <OverviewControls job={job} busy={busy} action={action}/>
  if(job.archived)return <JobArticle {...article}>
    <div className="job-card__top"><small>#{job.id} · {overview && 'Archived · '}{statusLabel(job.status)} · {job.notes.length} notes</small>
      {project}
      <ZoomButton job={job} openZoom={openZoom}/></div>
    <h3>{job.title}</h3>
    <p className="job-card__detail-text">{job.plan}</p>
    {job.activity && <ArchivedActivity job={job} now={now} editor={editor}/>}
    <Progress job={job}/>
    {overviewControls}
    <JobControls job={job} busy={busy} action={action} openMove={openMove}/>
  </JobArticle>
  // While editing, show a separate saved copy only for a conflicting change.
  const showSavedPlan = !job.activity || !editor.draft ||
    (editor.draft.base !== job.activity.planRevision && editor.draft.text !== job.plan)
  const notes = Array.isArray(job.notes) ? job.notes : [];
  const {blockers,attempts,other}=groupNotes(notes)
  const ideaCount=notes.filter(n=>n.kind==='task_idea').length
  const resolved=blockers.filter(n=>n.resolvedAt).length
  const updated = job.updatedAt;

  return (
    <JobArticle {...article} draggable={!busy && !parked && !!onDragStart} onDragStart={onDragStart} onDragEnd={onDragEnd}>
      <div className="job-card__top">
        {!parked && <span className={`job-card__status job-card__status--${String(job.status || 'open').toLowerCase().replace(/[^a-z0-9_-]/g, '')}`} aria-label={`Status: ${statusLabel(job.status) || 'Open'}`} />}
        <span className="job-card__index">{'#'+job.id}</span>
        {project}
        <ZoomButton job={job} openZoom={openZoom}/>
      </div>
      <div className="job-card__heading"><h3>{job.title}</h3>{!expanded && <p>{job.plan}</p>}</div>
      {job.activity && <ActivitySummary job={job} now={now}/>}
      <Progress job={job}/>
      <div className="job-card__meta">
        {(!parked || overview) && job.status && <span className="job-card__badge">{job.status==='done' && job.progress?.open ? `Done with ${job.progress.open} open gap${job.progress.open===1?'':'s'}` : statusLabel(job.status)}</span>}
         {!!(blockers.length-resolved) && <span className="job-card__badge open">{blockers.length-resolved} open</span>}
        {!!resolved && <span className="job-card__badge resolved">{resolved} resolved</span>}
        {!!attempts.length && <span className="job-card__badge partial">{attempts.length} workaround{attempts.length===1?'':'s'}</span>}
        {[...new Set(other.map(n=>n.kind))].map(kind=><span className={'job-card__badge job-card__note-kind--'+kind} key={kind}>{noteLabels[kind]}</span>)}
        {!!ideaCount && <span className="job-card__badge job-card__note-kind--idea">Ideas · {ideaCount}</span>}
        {updated && <span className="job-card__date">Updated {dateText(updated)}</span>}
      </div>
      <ParkJob job={job} busy={busy} action={action}/>
      {overviewControls}
      <button className="job-card__expand" type="button" aria-expanded={expanded} onClick={()=>setExpanded(open=>!open)}>
        {expanded ? 'Hide details' : editor.draft ? 'Details · Plan draft' : `Details${notes.length ? ` · ${notes.length}` : ''}`}<span aria-hidden="true">{expanded ? '−' : '+'}</span>
      </button>
      {expanded && <section className="job-card__details" aria-label="Plan details">
        {showSavedPlan && job.plan && <p className="job-card__detail-text">{job.plan}</p>}
        {job.activity && <ActivityDetails job={job} action={action} busy={busy} editor={editor}/>}
        <JobIdeas job={job}/>
        <JobNotes job={job} action={action} busy={busy} editor={editor}/>
        {canArchive && <JobControls job={job} busy={busy} action={action} openMove={openMove}/>}
      </section>}
    </JobArticle>
  );
}
