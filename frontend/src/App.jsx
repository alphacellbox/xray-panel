import { useState, useEffect } from 'react'
import { createPanel, request } from './panel'
import { Projects, Ideas } from './Projects'
import JobCard from './JobCard'
import { Notice } from './Notice'
import { useNotices } from './useNotices'
import { statusLabel } from './status'
import Activity from './Activity'
import Starfield from './Starfield'
import './App.css'

import { filters, matches, filteredJobs, toggleFilter } from './filters'

export default function App() {
  const [{ board, selected, error, saving, offline, changing }, publish] = useState({selected:new Set()})
  const [panel] = useState(()=>createPanel(request,publish))
  const {notice,dismiss,announce,sound,toggleSound}=useNotices(board,offline,error)
  const [now,setNow] = useState(Date.now)
  const [choice,setChoice] = useState({})
  const active = choice.project===board?.projectId ? choice.value || [] : []
  const ideas=active.includes('idea')
  const setFilter = key => setChoice({project:board?.projectId,value:toggleFilter(active,key)})
  const busy = !!(saving||offline||changing)
  const change = (path,fields) => panel.change(path,fields,board.projectId)
  const jobs = (board?.jobs || []).map(job=>job.status==='running' ? {...job,status:'inprogress'} : job)
  const [drag,setDrag] = useState(null)
  const [target,setTarget] = useState('')
  const statuses=['planned','paused','inprogress','blocked','done']
  function action(id,operation,fields,revision=board.revision) {
    return change('/jobs/'+id+'/action',{action:operation,revision,...fields})
  }
  function endDrag(){
    setDrag(null)
    setTarget('')
  }
  function startDrag(e,job){
    if(busy || e.target.closest('button,input,select,textarea,form')){e.preventDefault();return}
    e.dataTransfer.effectAllowed='move'
    e.dataTransfer.setData('text/plain',String(job.id))
    setDrag({id:job.id,status:job.status,canBlock:job.notes.some(n=>n.kind==='blocker' && !n.resolvedAt),project:board.projectId,revision:board.revision})
  }
  function accepts(status){
    return drag && (status!=='blocked'||drag.canBlock) && !busy && drag.project===board.projectId && drag.status!==status
  }
  function drop(e,status){
    e.preventDefault()
    if(accepts(status) && e.dataTransfer.getData('text/plain')===String(drag.id))
      action(drag.id,'update_job_status',{status},drag.revision)
    endDrag()
  }
  const visible = filteredJobs(jobs,ideas ? [] : active)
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
          <button className={'ghost '+(sound?'active':'')} data-sound-toggle onClick={toggleSound} aria-pressed={sound} title="Two notes for approvals, a soft wave for other updates">Sound {sound?'on':'off'}</button>
        </div>
      </header>
      {board && <Projects key={'project-'+board.projectId} board={board} busy={busy} change={change}/>}
      <p className="hint">Drag cards to change status. Select jobs, wait for “Synced”, then ask your AI to read your selection. Approve proposed changes here.</p>
      {offline && <p className="error" role="alert">⚠ Panel offline. Displayed information may be outdated. Retrying…</p>}
      {error && <p className="error" role="alert">⚠ {error} <button className="ghost" onClick={panel.dismiss}>Dismiss</button></p>}
      {board && <Activity key={'activity-'+board.projectId} board={board} announce={announce} refresh={panel.refresh} saving={busy}/>}
      <nav className="filters" aria-label="Project views">
        {Object.entries(filters).map(([key,label])=>
          <button key={key} className={'filter '+key} aria-pressed={key ? active.includes(key) : !active.length} onClick={()=>setFilter(key)}>
            {label} <b>{count(key)}</b>
          </button>)}
        <small role="status">{offline ? 'Offline' : busy ? 'Saving…' : !board ? 'Loading…' : error ? 'Check selection' : '✓ Synced'}</small>
      </nav>
      {active.length>1 && <div className="match-summary" role="status">
        <strong>{visible.length} of {jobs.length} jobs</strong> match {active.map(k=>filters[k]).join(' + ')}
        <button type="button" onClick={()=>setFilter('')}>Clear filters</button>
      </div>}
      {ideas && board
        ? <Ideas key={board.projectId} board={board} busy={busy} change={change}/>
        : <div className="columns" inert={!!(offline||changing)}>
        {(active.includes('finished') && !drag ? ['done'] : statuses).map(status=>{
          const unavailable=drag && status==='blocked' && !drag.canBlock
          const list=visible.filter(j=>j.status===status)
          const n=list.filter(j=>selected.has(j.id)).length
          return <section key={status} className={'col '+status+(unavailable?' drop-unavailable':'')+(target===status?' drop-target':'')}
            onDragOver={e=>{if(accepts(status)){e.preventDefault();e.dataTransfer.dropEffect='move';setTarget(status)}}}
            onDragLeave={e=>{if(!e.currentTarget.contains(e.relatedTarget))setTarget('')}}
            onDrop={e=>drop(e,status)}>
            <div className="col-head">
              <label className="check">
                <input type="checkbox" checked={n>0&&n===list.length} disabled={!list.length}
                  ref={el=>{if(el)el.indeterminate=n>0&&n<list.length}}
                  onChange={()=>toggle(list.map(j=>j.id))} aria-label={'Select visible '+statusLabel(status)}/>
                <span className="box"/>
              </label>
              <h2>{statusLabel(status)}</h2><span className="pill">{list.length}</span>
            </div>
            {unavailable && <p className="drop-reason">This job has no open blocker.</p>}
            {list.map(job=><JobCard key={job.id} job={job} statuses={statuses} action={action} busy={busy}
              onDragStart={e=>startDrag(e,job)} onDragEnd={endDrag} checked={selected.has(job.id)}
              onToggle={id=>toggle([id])} now={now} selectedAt={selected.has(job.id)?job.selectedAt:null}/>)}
            {!list.length && <div className="empty">{!board?'Waiting for jobs…':active.length?'No matching jobs':'No jobs yet'}</div>}
          </section>
        })}
      </div>}
    </main>
  </>
}
