import { statusLabel } from './status'
import { Progress } from './Gaps'
import { ActivitySummary, ActivityDetails } from './JobActivity.jsx'
import { useState } from 'react';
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

function Blocker({note,attempts,job,action,busy}) {
  const [editing,setEditing]=useState(false)
  const [resolution,setResolution]=useState('')
  async function resolve(e) {
    e.preventDefault()
    if(resolution.trim() && await action(job.id,'resolve_blocker',{blockerId:note.id,resolution:resolution.trim()})){
      setEditing(false)
      setResolution('')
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
        <select aria-label={'Outcome for W-'+w.id} className={w.outcome || ''} value={w.outcome || ''} disabled={busy}
          onChange={e=>action(job.id,'update_workaround',{workaroundId:w.id,outcome:e.target.value})}>
          {!w.outcome && <option value="" disabled>Outcome not recorded</option>}
          <option value="failed">Failed</option><option value="partial">Partial</option><option value="successful">Successful</option>
        </select>
      </div>
    </div>)}
    {note.resolvedAt ? <div className="resolution">
        <span className="attempt-dot" aria-hidden="true"/>
        <strong>Resolved</strong> · {dateText(note.resolvedAt)}
        <p>{note.resolution}</p>
      </div>
      : editing ? <form onSubmit={resolve}>
        <textarea aria-label="Resolution" placeholder="How was this resolved?" required value={resolution} onChange={e=>setResolution(e.target.value)}/>
        <button className="ghost" disabled={busy||!resolution.trim()}>Resolve</button>
        <button type="button" className="ghost" onClick={()=>setEditing(false)}>Cancel</button>
      </form> : <button className="ghost" disabled={busy} onClick={()=>setEditing(true)}>Mark resolved</button>}
  </li>
}

export function JobArticle({job, openMove, ...props}) {
  function show(e) {
    if (e.target.closest('input, textarea, select, [contenteditable]')) return
    openMove(job, e)
  }
  function shortcut(e) {
    if (e.key === 'ContextMenu' || (e.shiftKey && e.key === 'F10')) show(e)
  }
  return <article {...props} data-job={job.id} aria-label={job.title}
    tabIndex={openMove ? 0 : undefined} aria-haspopup={openMove ? 'menu' : undefined}
    aria-keyshortcuts={openMove ? 'Shift+F10' : undefined} onKeyDown={openMove && shortcut} onContextMenu={openMove && show}/>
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
    {openMove && <button type="button" className="ghost move-job" disabled={busy} aria-haspopup="menu"
      onClick={e=>openMove(job,e)}>Move to project</button>}
    {job.archived
      ? <button className="ghost" disabled={busy} onClick={()=>action(job.id,'restore_job',{})}>Restore to {statusLabel(job.status)}</button>
      : <button className="ghost" disabled={busy} onClick={archive}>Archive</button>}
    <button className="ghost purge" disabled={busy} onClick={remove}>Delete permanently</button>
  </div>
}

export default function JobCard({ job, editor, action, busy, onDragStart, onDragEnd, checked, onToggle, now, selectedAt, canArchive, openMove }) {
  const parked = job.status==='backlog'
  const [expanded, setExpanded] = useState(!!editor.draft);
  // While editing, show a separate saved copy only for a conflicting change.
  const showSavedPlan = !job.activity || !editor.draft ||
    (editor.draft.base !== job.activity.planRevision && editor.draft.text !== job.plan)
  const notes = Array.isArray(job.notes) ? job.notes : [];
  const blockers=notes.filter(n=>n.kind==='blocker')
  const resolved=blockers.filter(n=>n.resolvedAt).length
  const attempts=notes.filter(n=>n.kind==='workaround')
  const other=notes.filter(n=>n.kind!=='blocker' && !(['workaround','discovery'].includes(n.kind) && blockers.some(b=>b.id===n.blockerId)))
  const select = () => onToggle(job.id);
  const updated = job.updatedAt;
  const selectedTime = selectedAt && now ? Math.max(0, Math.floor((new Date(now) - new Date(selectedAt)) / 60000)) : null;

  return (
    <JobArticle job={job} openMove={openMove} draggable={!busy && !parked} onDragStart={onDragStart} onDragEnd={onDragEnd} className={`job-card${checked ? ' is-selected' : ''}`} onClick={select}>
      <div className="job-card__top">
        {!parked && <span className={`job-card__status job-card__status--${String(job.status || 'open').toLowerCase().replace(/[^a-z0-9_-]/g, '')}`} aria-label={`Status: ${statusLabel(job.status) || 'Open'}`} />}
        <span className="job-card__index">{'#'+job.id}</span>
        <div className="job-card__heading"><h3>{job.title}</h3>{!expanded && <p>{job.plan}</p>}</div>
        <label className="job-card__check" onClick={(e) => e.stopPropagation()}>
          <input type="checkbox" checked={Boolean(checked)} onChange={select} aria-label={`Select ${job.title || job.name || 'plan'}`} />
          <span aria-hidden="true" />
        </label>
      </div>
      {job.activity && <ActivitySummary job={job} now={now}/>}
      <Progress job={job}/>
      <div className="job-card__meta">
        {!parked && job.status && <span className="job-card__badge">{job.status==='done' && job.progress?.open ? `Done with ${job.progress.open} open gap${job.progress.open===1?'':'s'}` : statusLabel(job.status)}</span>}
         {!!(blockers.length-resolved) && <span className="job-card__badge open">{blockers.length-resolved} open</span>}
        {!!resolved && <span className="job-card__badge resolved">{resolved} resolved</span>}
        {!!attempts.length && <span className="job-card__badge partial">{attempts.length} workaround{attempts.length===1?'':'s'}</span>}
        {[...new Set(other.map(n=>n.kind))].map(kind=><span className={'job-card__badge job-card__note-kind--'+kind} key={kind}>{noteLabels[kind]}</span>)}
        {updated && <span className="job-card__date">Updated {dateText(updated)}</span>}
        {selectedTime !== null && <span className="job-card__date">Selected {selectedTime}m ago</span>}
      </div>
      {(parked || job.status==='planned') && <button type="button" className="ghost park-job" disabled={busy}
        onClick={e=>{e.stopPropagation();action(job.id,'update_job_status',{status:parked?'planned':'backlog'})}}>
        {parked?'Move to Planned':'Move to Backlog'}
      </button>}
      <button className="job-card__expand" type="button" aria-expanded={expanded} onClick={(e) => { e.stopPropagation(); setExpanded((open) => !open); }}>
        {expanded ? 'Hide details' : editor.draft ? 'Details · Plan draft' : `Details${notes.length ? ` · ${notes.length}` : ''}`}<span aria-hidden="true">{expanded ? '−' : '+'}</span>
      </button>
      {expanded && <section className="job-card__details" onClick={e=>e.stopPropagation()} aria-label="Plan details">
        {showSavedPlan && job.plan && <p className="job-card__detail-text">{job.plan}</p>}
        {job.activity && <ActivityDetails job={job} action={action} busy={busy} editor={editor}/>}
        {!!blockers.length && <ul className="job-card__notes blocker-tree">
          {blockers.map(note=><Blocker key={note.id} note={note} job={job}
            attempts={attempts.filter(w=>w.blockerId===note.id)} action={action} busy={busy}/>)}
        </ul>}
        {other.length ? <ul className="job-card__notes">{other.map((note) => <li key={note.id}>
          <div className="job-card__note-head"><span className={`job-card__note-kind job-card__note-kind--${note.kind}`}>#{note.id} · {noteLabels[note.kind] || note.kind}</span>{note.createdAt && <time>{dateText(note.createdAt)}</time>}</div>
          <p>{note.text}</p>{note.blockerId && <small>Blocker · {note.blockerId}</small>}
        </li>)}</ul> : !notes.length && <p className="job-card__empty">No notes yet.</p>}
        {canArchive && <JobControls job={job} busy={busy} action={action} openMove={openMove}/>}
      </section>}
    </JobArticle>
  );
}
