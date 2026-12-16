import { useState } from 'react';
import './JobCard.css';

const noteLabels = {
  blocker: 'Blocker', workaround: 'Workaround', unfinished: 'Unfinished',
  discovery: 'Discovery', missing: 'Missing',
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
  return <li className="problem">
    <div className="problem-head">
      <strong>B-{note.id}</strong>
      <span className={note.resolvedAt?'resolved':'open'}>{note.resolvedAt?'Resolved':'Open'}</span>
    </div>
    <p>{note.text}</p>
    <small>Job #{job.id} · {dateText(note.createdAt)}</small>
    {attempts.map(w=><div key={w.id} className="attempt">
      <div className="problem-head">
        <strong>W-{w.id}</strong>
        <select aria-label={'Outcome for W-'+w.id} className={w.outcome || ''} value={w.outcome || ''} disabled={busy}
          onChange={e=>action(job.id,'update_workaround',{workaroundId:w.id,outcome:e.target.value})}>
          {!w.outcome && <option value="" disabled>Outcome not recorded</option>}
          <option value="failed">Failed</option><option value="partial">Partial</option><option value="successful">Successful</option>
        </select>
      </div>
      <p>{w.text}</p><small>{dateText(w.createdAt)}</small>
    </div>)}
    {note.resolvedAt ? <div className="resolution"><strong>Resolved · {dateText(note.resolvedAt)}</strong><p>{note.resolution}</p></div>
      : editing ? <form onSubmit={resolve}>
        <textarea aria-label="Resolution" placeholder="How was this resolved?" required value={resolution} onChange={e=>setResolution(e.target.value)}/>
        <button className="ghost" disabled={busy||!resolution.trim()}>Resolve</button>
        <button type="button" className="ghost" onClick={()=>setEditing(false)}>Cancel</button>
      </form> : <button className="ghost" disabled={busy} onClick={()=>setEditing(true)}>Mark resolved</button>}
  </li>
}

export default function JobCard({ job, statuses, action, busy, onDragStart, onDragEnd, checked, onToggle, now, selectedAt }) {
  const [expanded, setExpanded] = useState(false);
  const notes = Array.isArray(job.notes) ? job.notes : [];
  const blockers=notes.filter(n=>n.kind==='blocker')
  const resolved=blockers.filter(n=>n.resolvedAt).length
  const attempts=notes.filter(n=>n.kind==='workaround')
  const other=notes.filter(n=>n.kind!=='blocker' && (n.kind!=='workaround'||!blockers.some(b=>b.id===n.blockerId)))
  const select = () => onToggle(job.id);
  const updated = job.updatedAt;
  const selectedTime = selectedAt && now ? Math.max(0, Math.floor((new Date(now) - new Date(selectedAt)) / 60000)) : null;

  return (
    <article draggable={!busy} onDragStart={onDragStart} onDragEnd={onDragEnd} className={`job-card${checked ? ' is-selected' : ''}`} aria-label={job.title} onClick={select}>
      <div className="job-card__top">
        <span className={`job-card__status job-card__status--${String(job.status || 'open').toLowerCase().replace(/[^a-z0-9_-]/g, '')}`} aria-label={`Status: ${job.status || 'Open'}`} />
        <span className="job-card__index">{'#'+job.id}</span>
        <div className="job-card__heading"><h3>{job.title}</h3><p>{job.plan}</p></div>
        <label className="job-card__check" onClick={(e) => e.stopPropagation()}>
          <input type="checkbox" checked={Boolean(checked)} onChange={select} aria-label={`Select ${job.title || job.name || 'plan'}`} />
          <span aria-hidden="true" />
        </label>
      </div>
      <div className="job-card__meta">
        {job.status && <span className="job-card__badge">{job.status}</span>}
         {!!(blockers.length-resolved) && <span className="job-card__badge open">{blockers.length-resolved} open</span>}
        {!!resolved && <span className="job-card__badge resolved">{resolved} resolved</span>}
        {!!attempts.length && <span className="job-card__badge partial">{attempts.length} workaround{attempts.length===1?'':'s'}</span>}
        {[...new Set(other.map(n=>n.kind))].map(kind=><span className={'job-card__badge job-card__note-kind--'+kind} key={kind}>{noteLabels[kind]}</span>)}
        {updated && <span className="job-card__date">Updated {dateText(updated)}</span>}
        {selectedTime !== null && <span className="job-card__date">Selected {selectedTime}m ago</span>}
      </div>
      <button className="job-card__expand" type="button" aria-expanded={expanded} onClick={(e) => { e.stopPropagation(); setExpanded((open) => !open); }}>
        {expanded ? 'Hide details' : `Details${notes.length ? ` · ${notes.length}` : ''}`}<span aria-hidden="true">{expanded ? '−' : '+'}</span>
      </button>
      {expanded && <section className="job-card__details" onClick={e=>e.stopPropagation()} aria-label="Plan details">
        <label className="status-choice">Status
          <select value={job.status} disabled={busy} onChange={e=>action(job.id,'update_job_status',{status:e.target.value})}>
            {statuses.map(status=><option key={status}>{status}</option>)}
          </select>
        </label>
        {job.plan && <p className="job-card__detail-text">{job.plan}</p>}
        {notes.length ? <ul className="job-card__notes">{blockers.map(note=>
          <Blocker key={note.id} note={note} job={job} attempts={attempts.filter(w=>w.blockerId===note.id)} action={action} busy={busy}/>
        )}{other.map((note) => <li key={note.id}>
          <div className="job-card__note-head"><span className={`job-card__note-kind job-card__note-kind--${note.kind}`}>#{note.id} · {noteLabels[note.kind] || note.kind}</span>{note.createdAt && <time>{dateText(note.createdAt)}</time>}</div>
          <p>{note.text}</p>{note.blockerId && <small>Blocker · {note.blockerId}</small>}
        </li>)}</ul> : <p className="job-card__empty">No notes yet.</p>}
      </section>}
    </article>
  );
}
