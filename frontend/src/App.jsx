import { useState, useEffect, useLayoutEffect, useRef } from 'react'
import Governance from './Governance'
import Permissions from './Permissions'
import StatusMoves from './StatusMoves'
import { createPanel, request } from './panel'
import { Projects, Ideas } from './Projects'
import JobCard, { JobArticle, JobControls } from './JobCard'
import { ArchivedActivity } from './JobActivity.jsx'
import { usePlanDrafts } from './usePlanDrafts.js'
import MoveJobMenu from './MoveJobMenu'
import { Notice, AlertSettings } from './Notice'
import { DoneProgress, GapView, Progress } from './Gaps'
import { useNotices } from './useNotices'
import { statusLabel } from './status'
import Activity from './Activity'
import Starfield from './Starfield'
import './App.css'

import { filters, matches, filteredJobs, toggleFilter } from './filters'

export default function App() {
  const [{ board, selected, error, saving, offline, changing }, publish] = useState({selected:new Set()})
  const [panel] = useState(()=>createPanel(request,publish))
  const {notice,dismiss,announce,sound,toggleSound,alerts}=useNotices(board,offline,error)
  const [now,setNow] = useState(Date.now)
  const [choice,setChoice] = useState({})
  const editorFor = usePlanDrafts()
  const arrival=useRef(null)
  function approved({ideaId,jobId},source,operation,destination) {
    if(!ideaId && !jobId)return
    arrival.current={project:board.projectId,revision:board.revision,source,
      selector:ideaId?`[data-idea="${ideaId}"]`:`[data-job="${jobId}"]`}
    if(ideaId || operation==='create_job' || operation==='update_job_status')
      setChoice({project:board.projectId,value:ideaId?['idea']:destination==='backlog'?['backlog']:[]})
  }
  useLayoutEffect(()=>{
    const move=arrival.current
    if(!move || !board || board.revision===move.revision)return
    arrival.current=null
    if(board.projectId!==move.project)return
    const card=document.querySelector(move.selector)
    if(!card)return
    card.scrollIntoView({block:'nearest',behavior:'instant'})
    if(matchMedia('(prefers-reduced-motion: reduce)').matches)return
    const dest=card.getBoundingClientRect()
    const x=move.source.left+move.source.width/2-dest.left-dest.width/2
    const y=Math.max(50,Math.min(innerHeight-50,move.source.top+50))-dest.top-60
    card.animate([
      {transform:`translate(${x}px,${y}px) scale(.35)`,opacity:.15},
      {transform:'translate(0,0) scale(1.035)',opacity:1,boxShadow:'0 0 34px var(--c)',offset:.76},
      {transform:'translate(0,0) scale(1)',opacity:1}
    ],{duration:740,easing:'cubic-bezier(.22,.7,.32,1)',id:'approval-arrival'})
  },[board])
  const active = choice.project===board?.projectId ? choice.value || [] : []
  const ideas=active.includes('idea')
  const backlog=active.includes('backlog')
  const archived=active.includes('archived')
  const setFilter = key => setChoice({project:board?.projectId,value:toggleFilter(active,key)})
  const busy = !!(saving||offline||changing)
  const change = (path,fields) => panel.change(path,fields,board.projectId)
  const cards=(board?.jobs || []).map(j=>({...j,activity:board.activity?.[j.id],offline,
    progress:board.progress ? board.progress[j.id] || {} : undefined}))
  const parked=cards.filter(job=>job.status==='backlog')
  const jobs = cards.filter(job=>job.status!=='backlog').map(job=>job.status==='running' ? {...job,status:'inprogress'} : job)
  const [drag,setDrag] = useState(null)
  const [target,setTarget] = useState('')
  const [move,setMove] = useState(null)
  const openMove = board?.canMoveJobs ? (job, e) => {
    if (busy || drag) return
    const trigger = e.currentTarget
    const rect = trigger.getBoundingClientRect()
    const pointer = e.type === 'contextmenu' && (e.clientX || e.clientY)
    e.preventDefault()
    e.stopPropagation()
    setMove({job, trigger, revision:board.revision,
      x:pointer ? e.clientX : rect.left + 12,
      y:pointer ? e.clientY : Math.min(rect.bottom + 4, rect.top + 42)})
  } : null
  // A refreshed board invalidates the list of project names and the job snapshot together.
  if (move && (busy || drag || !openMove || move.revision !== board.revision || move.job.projectId !== board.projectId)) setMove(null)
  const statuses=['planned','paused','inprogress','blocked','done']
  function action(id,operation,fields,revision=board.revision) {
    return change('/jobs/'+id+'/action',{action:operation,revision,...fields}).then(ok=>{
      if(ok && operation==='restore_job')setFilter(board.archived.find(j=>j.id===id)?.status==='backlog'?'backlog':'')
      if(ok && operation==='update_job_status' && (fields.status==='backlog'||backlog))
        setFilter(fields.status==='backlog'?'backlog':'')
      return ok
    })
  }
  function endDrag(){
    setDrag(null)
    setTarget('')
  }
  function startDrag(e,job){
    if(busy || e.target.closest('button,input,select,textarea,form')){e.preventDefault();return}
    e.dataTransfer.effectAllowed='move'
    e.dataTransfer.setData('text/plain',String(job.id))
    setDrag({id:job.id,status:job.status,uncovered:job.uncoveredBlockerIds||[],canBlock:job.notes.some(n=>n.kind==='blocker' && !n.resolvedAt),project:board.projectId,revision:board.revision})
  }
  function accepts(status){
    return drag && (status!=='blocked'||drag.canBlock) && (status!=='done'||!drag.uncovered.length) && !busy && drag.project===board.projectId && drag.status!==status
  }
  function drop(e,status){
    e.preventDefault()
    if(accepts(status) && e.dataTransfer.getData('text/plain')===String(drag.id))
      action(drag.id,'update_job_status',{status},drag.revision)
    endDrag()
  }
  const visible = filteredJobs(jobs,ideas || backlog || archived ? [] : active)
  function count(key) {
    if (!key) return jobs.length
    if (key==='idea') return board?.ideas.length || 0
    return active.includes(key) ? visible.length : visible.filter(job=>matches(job,key)).length
  }
  useEffect(()=>{
    panel.refresh()
    const refresh = setInterval(()=>panel.refresh(),3000)
    const clock = setInterval(()=>setNow(Date.now()),15000)
    return ()=>{clearInterval(refresh);clearInterval(clock)}
  },[panel])
  function toggle(ids) {
    const next = new Set(panel.current())
    const add = ids.some(id=>!next.has(id))
    ids.forEach(id=>add ? next.add(id) : next.delete(id))
    panel.choose(next)
  }
  return <>
    <Starfield/>
    <Notice notice={notice} dismiss={dismiss}/>
    <main>
      <header>
        <h1><span>X-Ray</span> Panel</h1>
        <div className="toolbar">
          <div className={'selected-count '+(selected.size?'on':'')}>{selected.size} selected</div>
          {selected.size>0 && <button className="ghost" disabled={offline||changing} onClick={()=>panel.choose([])}>Clear selection</button>}
          {board?.governance && <Governance key={'governance-'+board.projectId} board={board} change={change} busy={busy}/>}
          {board?.actionOptions && <Permissions key={board.projectId} board={board} change={change} busy={busy}/>}
          <button className={'ghost '+(sound?'active':'')} data-sound-toggle onClick={toggleSound} aria-pressed={sound} title="Two notes for approvals, a soft low tone for updates">Sound {sound?'on':'off'}</button>
          <AlertSettings {...alerts}/>
        </div>
      </header>
      {board && <Projects key={'project-'+board.projectId} board={board} busy={busy} change={change}/>}
      {offline && <p className="error" role="alert">⚠ Panel offline. Displayed information may be outdated. Retrying…</p>}
      {error && <p className="error" role="alert">⚠ {error} <button className="ghost" onClick={panel.dismiss}>Dismiss</button></p>}
      {board && <Activity key={'activity-'+board.projectId} board={board} announce={announce} refresh={panel.refresh} saving={busy} onApproved={approved}/>}
      <nav className="filters" aria-label="Project views">
        {Object.entries(filters).map(([key,label])=>
          <button key={key} className={'filter '+key} aria-pressed={key ? active.includes(key) : !active.length} onClick={()=>setFilter(key)}>
            {label} <b>{count(key)}</b>
          </button>)}
        {board?.progress && <GapView key={board.projectId} board={board} change={change} busy={busy}/>}
        <button className="filter backlog" aria-pressed={backlog} onClick={()=>setFilter('backlog')}>
          Backlog <b>{parked.length}</b></button>
        {board?.archived && <button className="filter archived" aria-pressed={archived} onClick={()=>setFilter('archived')}>
          Archived <b>{board.archived.length}</b></button>}
        <small role="status">{offline ? 'Offline' : busy ? 'Saving…' : !board ? 'Loading…' : error ? 'Check selection' : '✓ Synced'}</small>
      </nav>
      {active.length>1 && <div className="match-summary" role="status">
        <strong>{visible.length} of {jobs.length} jobs</strong> match {active.map(k=>filters[k]).join(' + ')}
        <button type="button" onClick={()=>setFilter('')}>Clear filters</button>
      </div>}
      {backlog && board
        ? <section className="col idea-view backlog-view" key={board.projectId} aria-label="Backlog">
          <form onSubmit={async e=>{
            e.preventDefault()
            const form=e.currentTarget
            const {title,plan}=Object.fromEntries(new FormData(form))
            if(title.trim() && plan.trim() && await change('/backlog',{title,plan}))form.reset()
          }}>
            <input required pattern=".*\S.*" maxLength={200} name="title" aria-label="Backlog title" placeholder="Job title" disabled={busy}/>
            <textarea required name="plan" rows={2} aria-label="Backlog plan" placeholder="Plan or description" disabled={busy}
              onInput={e=>e.target.setCustomValidity(e.target.value.trim()?'':'Enter a plan')}/>
            <button type="submit" disabled={busy}>Add to Backlog</button>
          </form>
          {!parked.length && <div className="empty">No backlog jobs. Add one here or move a job from Planned.</div>}
          <div className="idea-grid">
            {parked.map(job=><JobCard key={job.id} job={job} editor={editorFor(job)} action={action} busy={busy} canArchive={!!board.archived} openMove={openMove}
              checked={selected.has(job.id)} onToggle={id=>toggle([id])} now={now} selectedAt={selected.has(job.id)?job.selectedAt:null}/>)}
          </div>
        </section>
        : archived && board?.archived
        ? <section className="idea-grid" aria-label="Archived jobs">
          {!board.archived.length && <div className="empty">No archived jobs</div>}
          {board.archived.map(job=><JobArticle job={job} className="job-card archived-card" key={job.id} openMove={openMove}>
            <small>#{job.id} · {statusLabel(job.status)} · {job.notes.length} notes</small>
            <h3>{job.title}</h3>
            <p className="job-card__detail-text">{job.plan}</p>
            {board.activity?.[job.id] && <ArchivedActivity job={{...job,activity:board.activity[job.id],offline}} now={now} editor={editorFor(job)}/>}
            {board.progress && <Progress job={{...job,progress:board.progress[job.id]||{}}}/>}
            <JobControls job={job} busy={busy} action={action} openMove={openMove}/>
          </JobArticle>)}
        </section>
        : ideas && board
        ? <Ideas key={board.projectId} board={board} busy={busy} change={change}/>
        : <StatusMoves board={board} arrival={arrival} changing={changing}>
        <div className="columns" inert={!!(offline||changing)}>
        {(active.includes('finished') && !drag ? ['done'] : statuses).map(status=>{
          const unavailable=drag && ((status==='blocked' && !drag.canBlock) || (status==='done' && drag.uncovered.length>0))
          const list=visible.filter(j=>j.status===status)
          const n=list.filter(j=>selected.has(j.id)).length
          return <section key={status} className={'col '+status+(unavailable?' drop-unavailable':'')+(target===status?' drop-target':'')}
            onDragOver={e=>{if(accepts(status)){e.preventDefault();e.dataTransfer.dropEffect='move';setTarget(status)}}}
            onDragLeave={e=>{if(!e.currentTarget.contains(e.relatedTarget))setTarget('')}}
            onDrop={e=>drop(e,status)}>
            {status==='done' && board?.progress && <DoneProgress key={board.projectId} jobs={jobs}/>}
            <div className="col-head">
              <label className="check">
                <input type="checkbox" checked={n>0&&n===list.length} disabled={!list.length}
                  ref={el=>{if(el)el.indeterminate=n>0&&n<list.length}}
                  onChange={()=>toggle(list.map(j=>j.id))} aria-label={'Select visible '+statusLabel(status)}/>
                <span className="box"/>
              </label>
              <h2>{statusLabel(status)}</h2><span className="pill">{list.length}</span>
            </div>
            {unavailable && <p className="drop-reason" role="status">{status==='done'
              ? 'Resolve or add a Partial or Successful workaround for '+drag.uncovered.map(id=>'B-'+String(id).padStart(2,'0')).join(', ')+'.'
              : 'This job has no open blocker.'}</p>}
            {list.map(job=><JobCard key={job.id} job={job} editor={editorFor(job)} action={action} busy={busy} canArchive={!!board?.archived} openMove={openMove}
              onDragStart={e=>startDrag(e,job)} onDragEnd={endDrag} checked={selected.has(job.id)}
              onToggle={id=>toggle([id])} now={now} selectedAt={selected.has(job.id)?job.selectedAt:null}/>)}
            {!list.length && <div className="empty">{!board?'Waiting for jobs…':active.length?'No matching jobs':'No jobs yet'}</div>}
          </section>
        })}
      </div></StatusMoves>}
    </main>
    {move && <MoveJobMenu move={move} board={board} action={action} setMove={setMove}/>}
  </>
}
