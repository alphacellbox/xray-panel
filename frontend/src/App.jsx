import { useState, useEffect, useLayoutEffect, useRef } from 'react'
import Governance from './Governance'
import Permissions from './Permissions'
import StatusMoves from './StatusMoves'
import { createPanel, request } from './panel'
import { Projects, Ideas } from './Projects'
import Overview from './Overview'
import { useOverview } from './useOverview'
import { projectIcon } from './projectIcon'
import JobCard from './JobCard'
import JobZoom from './JobZoom'
import BoardZoom from './BoardZoom'
import { useJobDrafts } from './useJobDrafts.js'
import MoveJobMenu from './MoveJobMenu'
import { Notice, AlertSettings } from './Notice'
import { DoneProgress, GapView } from './Gaps'
import { useNotices } from './useNotices'
import { statusLabel } from './status'
import Activity from './Activity'
import Starfield from './Starfield'
import './App.css'

import { filters, matches, filteredJobs, toggleFilter } from './filters'

export default function App() {
  const [{ board, error, offline, changing, unavailable, projects = [], folders, project, serverProject }, publish] = useState({})
  const [panel] = useState(()=>createPanel(request,publish,window))
  const {notice,dismiss,announce,sound,toggleSound,alerts}=useNotices(board,offline,error)
  const [now,setNow] = useState(Date.now)
  const [choice,setChoice] = useState({})
  const editorFor = useJobDrafts()
  const [zoom,setZoom] = useState(null)
  const arrival=useRef(null)
  function approved({ideaId,jobId,linkedJobId},source,operation,destination) {
    if(!ideaId && !jobId)return
    arrival.current={project:board.projectId,revision:board.revision,source,
      selector:ideaId?`[data-idea="${ideaId}"]`:`[data-job="${linkedJobId ?? jobId}"]`}
    if(ideaId || linkedJobId || operation==='create_job' || operation==='update_job_status')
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
  const overview=active.includes('overview') && !!board?.overviewSent
  const projectId=board?.projectId
  const projectName=board?.projects.find(p=>p.id===projectId)?.name
  useEffect(()=>{
    const icon=document.querySelector('link[rel="icon"]')
    document.title=overview?'Overview':projectName || 'X-Ray Panel · Job board'
    icon.href=overview || !projectName ? '/favicon.svg' : projectIcon(projectId,projectName)
  },[overview,projectId,projectName])
  const backlog=active.includes('backlog')
  const archived=active.includes('archived')
  const setFilter = key => setChoice({project:board?.projectId,value:toggleFilter(active,key)})
  const busy = !!(offline||changing)
  const change = (path,fields) => panel.change(path,fields,board.projectId)
  const sent=board?.overviewSent && new Set(board.overviewSent)
  const summary=useOverview(overview?board:null,offline)
  const cardBusy=busy || (overview && summary.stale)
  const withDetails=j=>({...j,activity:board.activity?.[j.id],autoMode:board.autoMode,offline,sentToOverview:sent?.has(j.id),
    progress:board.progress ? board.progress[j.id] || {} : undefined})
  const cards=(board?.jobs || []).map(withDetails)
  const archivedCards=(board?.archived || []).map(withDetails)
  const parked=cards.filter(job=>job.status==='backlog')
  const jobs = cards.filter(job=>job.status!=='backlog').map(job=>job.status==='running' ? {...job,status:'inprogress'} : job)
  const [drag,setDrag] = useState(null)
  const [target,setTarget] = useState('')
  const [move,setMove] = useState(null)
  const view = overview ? 'overview' : archived ? 'archived' : backlog ? 'backlog' : ideas ? 'ideas' : 'board'
  function openZoom(job,trigger) {
    if(drag)return
    setMove(null)
    setZoom({projectId:board.projectId,source:job.projectId,view,id:job.id,trigger,x:window.scrollX,y:window.scrollY})
  }
  function closeZoom() {
    setMove(null)
    setZoom(null)
  }
  const openMove = board?.canMoveJobs ? (job, e) => {
    if (cardBusy || drag) return
    const trigger = e.currentTarget
    const rect = trigger.getBoundingClientRect()
    const pointer = e.type === 'contextmenu' && (e.clientX || e.clientY)
    e.preventDefault()
    e.stopPropagation()
    setMove({job, trigger, revision:board.revision, view, viewer:board.projectId,
      x:pointer ? e.clientX : rect.left + 12,
      y:pointer ? e.clientY : Math.min(rect.bottom + 4, rect.top + 42)})
  } : null
  // A refreshed board invalidates the list of project names and the job snapshot together.
  if (move && (cardBusy || drag || !openMove || move.revision!==board.revision || move.viewer!==board.projectId || move.view!==view)) setMove(null)
  const statuses=['planned','paused','inprogress','blocked','done']
  function action(id,operation,fields,revision=board.revision) {
    if(overview) {
      const job=summary.jobs.find(j=>j.id===id)
      if(cardBusy || !job)return Promise.resolve(false)
      return panel.overviewAction(job,operation,fields,revision,board.projectId)
    }
    if(operation==='send_to_overview')return change('/overview',{action:'send',id,revision})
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
  if (drag && drag.project!==board?.projectId) endDrag()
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
  const visible = filteredJobs(jobs,view==='board' ? active : [])
  // Restore and backlog actions can change the view and its jobs in the same render.
  // Only keep a dialog while the job is still visible in the view that opened it.
  const displayed=overview ? summary.jobs : archived ? archivedCards : backlog ? parked : visible
  const zoomed = zoom && zoom.projectId===board?.projectId && zoom.view===view &&
    displayed.find(j=>j.id===zoom.id && j.projectId===zoom.source)
  if(zoom && !zoomed)closeZoom()
  const cardProps={action,busy:cardBusy,now,canArchive:!!board?.archived,openMove,openZoom,overview}
  const moveMenu=move && <MoveJobMenu move={move} board={board} action={action} setMove={setMove}/>
  function count(key) {
    if (!key) return jobs.length
    if (key==='idea') return board?.ideas.length || 0
    return active.includes(key) ? visible.length : visible.filter(job=>matches(job,key)).length
  }
  useEffect(()=>{
    panel.refresh()
    window.addEventListener('popstate',panel.followHistory)
    const refresh = setInterval(()=>panel.refresh(),3000)
    const clock = setInterval(()=>setNow(Date.now()),15000)
    return ()=>{window.removeEventListener('popstate',panel.followHistory);clearInterval(refresh);clearInterval(clock)}
  },[panel])
  return <>
    <Starfield/>
    <Notice notice={notice} dismiss={dismiss}/>
    <main>
      <header>
        <h1><span>X-Ray</span> Panel</h1>
        <BoardZoom/>
        <div className="toolbar">
          {board?.governance && <Governance key={'governance-'+board.projectId} board={board} change={change} busy={busy}/>}
          {board?.actionOptions && <Permissions key={board.projectId} board={board} change={change} busy={busy}/>}
          <button className={'ghost '+(sound?'active':'')} data-sound-toggle onClick={toggleSound} aria-pressed={sound} title="Two notes for approvals, a soft low tone for updates">Sound {sound?'on':'off'}</button>
          <AlertSettings {...alerts}/>
        </div>
      </header>
      <Projects board={board} busy={busy} change={change} openProject={panel.open}
        projects={projects} folders={folders} project={project} unavailable={unavailable} serverProject={serverProject}/>
      {offline && <p className="error" role="alert">⚠ Panel offline. Displayed information may be outdated. Retrying…</p>}
      {error && <p className="error" role="alert">⚠ {error} <button className="ghost" onClick={panel.dismiss}>Dismiss</button></p>}
      {board && <Activity key={'activity-'+board.projectId} board={board} announce={announce} refresh={panel.refresh} saving={busy} onApproved={approved}/>}
      {board && <><nav className="filters" aria-label="Project views">
        {Object.entries(filters).map(([key,label])=>
          <button key={key} className={'filter '+key} aria-pressed={key ? active.includes(key) : !active.length} onClick={()=>setFilter(key)}>
            {label} <b>{count(key)}</b>
          </button>)}
        {sent && <button className="filter overview" aria-pressed={overview} onClick={()=>setFilter('overview')}>Overview</button>}
        {board?.progress && <GapView key={board.projectId} board={board} change={change} busy={busy}/>}
        <button className="filter backlog" aria-pressed={backlog} onClick={()=>setFilter('backlog')}>
          Backlog <b>{parked.length}</b></button>
        {board?.archived && <button className="filter archived" aria-pressed={archived} onClick={()=>setFilter('archived')}>
          Archived <b>{board.archived.length}</b></button>}
        <small role="status">{offline ? 'Offline' : busy ? 'Saving…' : !board ? 'Loading…' : error ? 'Check board' : '✓ Synced'}</small>
      </nav>
      {active.length>1 && <div className="match-summary" role="status">
        <strong>{visible.length} of {jobs.length} jobs</strong> match {active.map(k=>filters[k]).join(' + ')}
        <button type="button" onClick={()=>setFilter('')}>Clear filters</button>
      </div>}
      {overview
        ? <Overview key={board.projectId} board={board} busy={busy} change={change} overview={summary} cardProps={cardProps} editorFor={editorFor}/>
        : backlog && board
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
            {parked.map(job=><JobCard key={job.id} job={job} editor={editorFor(job)} {...cardProps}/>)}
          </div>
        </section>
        : archived && board?.archived
        ? <section className="idea-grid" aria-label="Archived jobs">
          {!board.archived.length && <div className="empty">No archived jobs</div>}
          {archivedCards.map(job=><JobCard key={job.id} job={job} editor={editorFor(job)} {...cardProps}/>)}
        </section>
        : ideas && board
        ? <Ideas key={board.projectId} board={board} busy={busy} change={change}/>
        : <StatusMoves board={board} arrival={arrival} changing={changing}>
        <div className="columns" inert={!!(offline||changing)}>
        {(active.includes('finished') && !drag ? ['done'] : statuses).map(status=>{
          const unavailable=drag && ((status==='blocked' && !drag.canBlock) || (status==='done' && drag.uncovered.length>0))
          const list=visible.filter(j=>j.status===status)
          return <section key={status} className={'col '+status+(unavailable?' drop-unavailable':'')+(target===status?' drop-target':'')}
            onDragOver={e=>{if(accepts(status)){e.preventDefault();e.dataTransfer.dropEffect='move';setTarget(status)}}}
            onDragLeave={e=>{if(!e.currentTarget.contains(e.relatedTarget))setTarget('')}}
            onDrop={e=>drop(e,status)}>
            {status==='done' && board?.progress && <DoneProgress key={board.projectId} jobs={jobs}/>}
            <div className="col-head">
              <h2>{statusLabel(status)}</h2><span className="pill">{list.length}</span>
            </div>
            {unavailable && <p className="drop-reason" role="status">{status==='done'
              ? 'Resolve or add a Partial or Successful workaround for '+drag.uncovered.map(id=>'B-'+String(id).padStart(2,'0')).join(', ')+'.'
              : 'This job has no open blocker.'}</p>}
            {list.map(job=><JobCard key={job.id} job={job} editor={editorFor(job)} {...cardProps}
              onDragStart={e=>startDrag(e,job)} onDragEnd={endDrag}/>)}
            {!list.length && <div className="empty">{!board?'Waiting for jobs…':active.length?'No matching jobs':'No jobs yet'}</div>}
          </section>
        })}
      </div></StatusMoves>}
      {zoomed && <JobZoom job={zoomed} editor={editorFor(zoomed)} {...cardProps} zoom={zoom} close={closeZoom} error={error}>
        {moveMenu}
      </JobZoom>}</>}
    </main>
    {!zoomed && moveMenu}
  </>
}
