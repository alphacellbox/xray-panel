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
  return <details className="idea-shelf" open={board.ideas.length>0}>
    <summary>✧ Ideas <span>{board.ideas.length}</span></summary>
    <ul>{board.ideas.map(idea=><li key={idea.id}>{idea.text}</li>)}</ul>
    <form onSubmit={add}>
      <input value={text} maxLength={500} aria-label="New idea" placeholder="Capture an idea for this project…"
        onChange={e=>setText(e.target.value)}/>
      <button className="ghost" disabled={busy||!text.trim()}>Add idea</button>
    </form>
  </details>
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
