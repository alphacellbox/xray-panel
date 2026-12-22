import { useLayoutEffect, useRef, useState } from 'react'
import JobCard from './JobCard'
import './Overview.css'

function ProjectMenu({projects,selected,disabled,choose}) {
  const [open,setOpen]=useState(false)
  const picker=useRef(null)
  const button=useRef(null)
  useLayoutEffect(()=>{
    if(!open)return
    picker.current.querySelector('[role="group"]').scrollIntoView({block:'nearest',behavior:'instant'})
    function outside(e) {
      if(!picker.current.contains(e.target))setOpen(false)
    }
    function escape(e) {
      if(e.key!=='Escape')return
      e.preventDefault()
      setOpen(false)
      button.current.focus({preventScroll:true})
    }
    document.addEventListener('pointerdown',outside)
    document.addEventListener('focusin',outside)
    document.addEventListener('keydown',escape)
    return ()=>{
      document.removeEventListener('pointerdown',outside)
      document.removeEventListener('focusin',outside)
      document.removeEventListener('keydown',escape)
    }
  },[open])
  return <div ref={picker} className="overview-picker">
    <button type="button" ref={button} className="ghost" aria-expanded={open} aria-controls={open?'overview-projects':undefined}
      onClick={()=>setOpen(value=>!value)}>Projects · {selected.size} selected
      <svg width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="1.7" aria-hidden="true"><path d="m3 6 5 5 5-5"/></svg>
    </button>
    {open && <div id="overview-projects" className="overview-projects" role="group" aria-label="Overview projects" aria-busy={disabled}>
      <p>Show Inprogress and Done tasks. Tasks sent individually stay until you remove them.</p>
      {projects.map(project=><label key={project.id}>
        <input type="checkbox" checked={selected.has(project.id)} aria-disabled={disabled}
          onChange={e=>{if(!disabled)choose(project.id,e.target.checked)}}/>
        {project.name}
      </label>)}
    </div>}
  </div>
}

export default function Overview({board,change,overview,cardProps,editorFor,busy}) {
  const {snapshot,jobs,failed,retry}=overview
  const selected=new Set(snapshot?.projectIds)
  const choose=(targetProjectId,selected)=>change('/overview',{action:'project',targetProjectId,selected,revision:snapshot.revision})
  return <section className="col overview-view" aria-label="Overview">
    <div className="col-head"><h2>Overview</h2>{snapshot && <>
      <span className="pill">{jobs.length}</span>
      <ProjectMenu projects={board.projects} selected={selected} disabled={cardProps.busy} choose={choose}/>
    </>}</div>
    {failed && <p className="error" role="alert">Could not refresh Overview. <button className="ghost" disabled={busy}
      onClick={retry}>Retry</button></p>}
    {!snapshot && !failed && <p role="status">Loading Overview…</p>}
    {snapshot && <>
      <div className="idea-grid" aria-label="Overview tasks">
        {jobs.map(job=><JobCard key={`${job.projectId}/${job.id}`} job={job} editor={editorFor(job)} {...cardProps}/>)}
      </div>
      {!jobs.length && <div className="empty">{selected.size ? 'No tasks to show.' : 'Choose projects above or use Send to Overview in a task’s details.'}</div>}
    </>}
  </section>
}
