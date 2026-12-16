import { useState } from 'react'

export function Projects({board, busy, change}) {
  const [creating,setCreating] = useState(false)
  const [name,setName] = useState('')
  async function create(e) {
    e.preventDefault()
    if (name.trim() && await change('/project',{name:name.trim()})) {
      setCreating(false)
      setName('')
    }
  }
  return <section className="project-row" aria-label="Project controls">
    <label className="project-picker">
      <span>Project</span>
      <select disabled={busy} value={board.projectId}
        onChange={e=>change('/project',{targetProjectId:Number(e.target.value)})}>
        {board.projects.map(p=><option key={p.id} value={p.id}>{p.name}</option>)}
      </select>
    </label>
    <button type="button" className="ghost" disabled={busy} aria-expanded={creating}
      onClick={()=>setCreating(!creating)}>{creating?'Cancel':'+ New project'}</button>
    <small>Project #{board.projectId} · Shared with chat</small>
    {creating && <form onSubmit={create}>
      <input autoFocus aria-label="Project name" placeholder="Project name" value={name}
        onChange={e=>setName(e.target.value)} maxLength={120} required />
      <button disabled={busy||!name.trim()} className="ghost accept">Create and open</button>
    </form>}
  </section>
}

export function Ideas({board, busy, change}) {
  const [text,setText] = useState('')
  async function add(e) {
    e.preventDefault()
    if (text.trim() && await change('/ideas',{text:text.trim()})) setText('')
  }
  return <section className="col idea-view" aria-label="Project ideas">
    <div className="col-head">
      <h2>Ideas</h2><span className="pill">{board.ideas.length}</span>
    </div>
    <form onSubmit={add}>
      <input value={text} maxLength={500} aria-label="New idea" placeholder="Capture an idea for this project…"
        onChange={e=>setText(e.target.value)}/>
      <button className="ghost" disabled={busy||!text.trim()}>Add idea</button>
    </form>
    <div className="idea-grid">
      {board.ideas.map(idea=>
        <article className="job-card idea-card" key={idea.id}>
          <div className="job-card__top">
            <span className="job-card__status" aria-hidden="true"/>
            <span className="job-card__index">#{idea.id}</span>
            <div className="job-card__heading"><h3>{idea.text}</h3></div>
          </div>
          <div className="job-card__meta">
            <span className="job-card__badge">Idea</span>
            <time className="job-card__date" dateTime={idea.createdAt}>{new Date(idea.createdAt).toLocaleDateString()}</time>
          </div>
        </article>)}
    </div>
    {!board.ideas.length && <div className="empty">No ideas yet</div>}
  </section>
}

export function MoveJob({job,projects,busy,change}) {
  const [target,setTarget]=useState('')
  if(projects.length<2)return null
  async function move() {
    const destination=projects.find(p=>p.id===Number(target))
    if(destination && window.confirm('Move “'+job.title+'” to “'+destination.name+'”? Its checkbox will be cleared.')){
      await change('/jobs/'+job.id+'/move',{targetProjectId:destination.id})
    }
  }
  return <div className="move-job">
    <select aria-label="Move to project" disabled={busy} value={target} onChange={e=>setTarget(e.target.value)}>
      <option value="">Move to project…</option>
      {projects.filter(p=>p.id!==job.projectId).map(p=><option key={p.id} value={p.id}>{p.name}</option>)}
    </select>
    <button className="ghost" disabled={busy||!target} onClick={move}>Move</button>
  </div>
}
