import { useState } from 'react'
import ProjectMenu from './ProjectMenu'
import { projectGroups } from './projectGroups'

export function Projects({board, busy, change, openProject, projects, folders, project, unavailable, serverProject}) {
  const groups = projectGroups(projects, folders)
  const selected = !unavailable && projects.some(p=>p.id===project) ? project : ''
  return <section className="project-row" aria-label="Project controls">
    {unavailable && <p className="error" role="alert">{serverProject
      ? `The server returned project #${serverProject} for this link to #${project}. Choose #${serverProject} below or update the panel server to open projects independently.`
      : project ? `Project #${project} is unavailable or was deleted. Choose another project.` : 'Invalid project link. Choose another project.'}</p>}
    <div className="project-chooser">
      <label className="project-picker">
        <span>Viewing Project</span>
        <select disabled={!projects.length || (busy && !!board)} value={selected}
          onChange={e=>openProject(Number(e.target.value))}>
          {selected==='' && <option disabled value="">{unavailable ? 'Choose a project' : 'Loading…'}</option>}
          {groups.map(group => {
            const options = group.projects.map(p => <option key={p.id} value={p.id}>#{p.id} — {p.name}</option>)
            return group.label ? <optgroup key={group.id} label={group.label}>{options}</optgroup> : options
          })}
        </select>
      </label>
      {board?.deletedProjects && <ProjectMenu key={project} board={board} busy={busy} change={change}/>}
    </div>
    {board && <NewProject key={project} board={board} busy={busy} change={change}/>}
  </section>
}

function NewProject({board, busy, change}) {
  const [creating,setCreating] = useState(false)
  const [name,setName] = useState('')
  const parent = board.folders?.find(folder => folder.projectIds.includes(board.projectId))
  const reserved = creating && board.deletedProjects?.some(p=>p.name.toLowerCase()===name.trim().toLowerCase())
  async function create(e) {
    e.preventDefault()
    if (name.trim() && await change('/project',{name:name.trim()})) {
      setCreating(false)
      setName('')
    }
  }
  return <>
    <button type="button" className="ghost" disabled={busy} aria-expanded={creating}
      onClick={()=>setCreating(!creating)}>{creating?'Cancel':'+ New project'}</button>
    {parent && <small className="project-folder-name" title={parent.name}>Folder: {parent.name}</small>}
    {creating && <form onSubmit={create}>
      <input autoFocus aria-label="Project name" placeholder="Project name" value={name}
        onChange={e=>setName(e.target.value)} maxLength={120} required />
      <button disabled={busy||!name.trim()||reserved} className="ghost accept">Create and open</button>
      {reserved &&
        <small>That name is reserved. Open ⋯ → Deleted projects to restore it.</small>}
    </form>}
  </>
}

export function Ideas({board, busy, change}) {
  const [text,setText] = useState('')
  const [view,setView]=useState('Active')
  const groups={Active:board.ideas,Archived:board.archivedIdeas||[],Deleted:board.deletedIdeas||[]}
  function act(idea,action) {
    const fields={action,revision:board.revision}
    if(action==='delete_idea' && !window.confirm(`Move idea #${idea.id} to Deleted? You can undo this.`))return
    if(action==='purge_idea'){
      if(!window.confirm(`Permanently delete idea #${idea.id} “${idea.text}” and its history? This cannot be undone.`))return
      fields.confirmText=idea.text
    }
    return change(`/ideas/${idea.id}/action`,fields)
  }
  async function add(e) {
    e.preventDefault()
    if (text.trim() && await change('/ideas',{text:text.trim()})) setText('')
  }
  return <section className="col idea-view" aria-label="Project ideas">
    <div className="col-head">
      <h2>Ideas</h2><span className="pill">{groups[view].length}</span>
    </div>
    <div className="actions">{Object.entries(groups).map(([name,list])=>
      <button key={name} className="ghost" aria-pressed={view===name} onClick={()=>setView(name)}>{name} ({list.length})</button>)}</div>
    {view==='Active' && <form onSubmit={add}>
      <input value={text} maxLength={500} aria-label="New idea" placeholder="Capture an idea for this project…"
        onChange={e=>setText(e.target.value)}/>
      <button className="ghost" disabled={busy||!text.trim()}>Add idea</button>
    </form>}
    <div className="idea-grid">
      {groups[view].map(idea=>
        <article className="job-card idea-card" data-idea={idea.id} key={idea.id}>
          <div className="job-card__top">
            <span className="job-card__status" aria-hidden="true"/>
            <span className="job-card__index">#{idea.id}</span>
            <div className="job-card__heading"><h3>{idea.text}</h3></div>
          </div>
          <div className="job-card__meta">
            <span className="job-card__badge">{view==='Active'?'Idea':view}</span>
            <time className="job-card__date" dateTime={idea.createdAt}>{new Date(idea.createdAt).toLocaleDateString()}</time>
          </div>
          <div className="actions">
            {view==='Deleted' ? <>
              <button className="ghost" disabled={busy} onClick={()=>change(`/history/${idea.historyId}/undo?projectId=${board.projectId}`,{})}>Undo delete</button>
              <button className="ghost danger" disabled={busy} onClick={()=>act(idea,'purge_idea')}>Delete permanently</button>
            </> : <>
              <button className="ghost" disabled={busy} onClick={()=>act(idea,view==='Active'?'archive_idea':'restore_idea')}>{view==='Active'?'Archive':'Restore'}</button>
              <button className="ghost danger" disabled={busy} onClick={()=>act(idea,'delete_idea')}>Delete</button>
            </>}
          </div>
        </article>)}
    </div>
    {!groups[view].length && <div className="empty">No {view.toLowerCase()} ideas</div>}
  </section>
}
