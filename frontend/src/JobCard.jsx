import { MoveJob } from './Projects'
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

export default function JobCard({ job, projects, busy, change, checked, onToggle, now, selectedAt }) {
  const [expanded, setExpanded] = useState(false);
  const notes = Array.isArray(job.notes) ? job.notes : [];
  const select = () => onToggle(job.id);
  const updated = job.updatedAt;
  const selectedTime = selectedAt && now ? Math.max(0, Math.floor((new Date(now) - new Date(selectedAt)) / 60000)) : null;

  return (
    <article className={`job-card${checked ? ' is-selected' : ''}`} aria-label={job.title} onClick={select}>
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
        {[...new Set(notes.map(n=>n.kind))].map(kind=><span className={'job-card__badge job-card__note-kind--'+kind} key={kind}>{noteLabels[kind]}</span>)}
        {updated && <span className="job-card__date">Updated {dateText(updated)}</span>}
        {selectedTime !== null && <span className="job-card__date">Selected {selectedTime}m ago</span>}
      </div>
      <button className="job-card__expand" type="button" aria-expanded={expanded} onClick={(e) => { e.stopPropagation(); setExpanded((open) => !open); }}>
        {expanded ? 'Hide details' : `Details${notes.length ? ` · ${notes.length}` : ''}`}<span aria-hidden="true">{expanded ? '−' : '+'}</span>
      </button>
      {expanded && <section className="job-card__details" onClick={e=>e.stopPropagation()} aria-label="Plan details">
        {job.plan && <p className="job-card__detail-text">{job.plan}</p>}
        {notes.length ? <ul className="job-card__notes">{notes.map((note) => <li key={note.id}>
          <div className="job-card__note-head"><span className={`job-card__note-kind job-card__note-kind--${note.kind}`}>#{note.id} · {noteLabels[note.kind] || note.kind}</span>{note.createdAt && <time>{dateText(note.createdAt)}</time>}</div>
          <p>{note.text}</p>{note.blockerId && <small>Blocker · {note.blockerId}</small>}
        </li>)}</ul> : <p className="job-card__empty">No notes yet.</p>}
        <MoveJob job={job} projects={projects} busy={busy} change={change}/>
      </section>}
    </article>
  );
}
