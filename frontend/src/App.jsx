import { useState, useEffect } from 'react'
import { createPanel, request } from './panel'
import { Projects, Ideas } from './Projects'
import JobCard from './JobCard'
import Activity from './Activity'
import Starfield from './Starfield'
import './App.css'

const filters = {'':'All jobs',blocker:'Blockers',workaround:'Workarounds',resolved:'Resolved',unfinished:'Unfinished',idea:'Ideas',discovery:'Discoveries',missing:'Missing',finished:'Finished'}
let audio
function ping(on) {
  try {
    audio ||= new AudioContext()
    const o = audio.createOscillator(), g = audio.createGain()
    o.frequency.value = on ? 880 : 520
    g.gain.setValueAtTime(0.04,audio.currentTime)
    g.gain.exponentialRampToValueAtTime(0.0001,audio.currentTime+0.14)
    o.connect(g).connect(audio.destination)
    o.start()
    o.stop(audio.currentTime+0.15)
  } catch { /* optional sound */ }
}

export default function App() {
  const [{ board, selected, error, saving, offline, changing }, publish] = useState({selected:new Set()})
  const [panel] = useState(()=>createPanel(request,publish))
  const [sound,setSound] = useState(()=>localStorage.getItem('xray-sound')==='1')
  const [now,setNow] = useState(Date.now)
  const [choice,setChoice] = useState({})
  const filter = choice.project===board?.projectId ? choice.value : ''
  const setFilter = value => setChoice({project:board?.projectId,value})
  const busy = !!(saving||offline||changing)
  const change = (path,fields) => panel.change(path,fields,board.projectId)
  const jobs = (board?.jobs || []).map(job=>job.status==='running' ? {...job,status:'inprogress'} : job)
  const [drag,setDrag] = useState(null)
  const [target,setTarget] = useState('')
  const statuses=['planned','inprogress','blocked','done']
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
    setDrag({id:job.id,status:job.status,project:board.projectId,revision:board.revision})
  }
  function accepts(status){
    return drag && !busy && drag.project===board.projectId && drag.status!==status
  }
  function drop(e,status){
    e.preventDefault()
    if(accepts(status) && e.dataTransfer.getData('text/plain')===String(drag.id))
      action(drag.id,'update_job_status',{status},drag.revision)
    endDrag()
  }
  function matching(key) {
    if (key==='idea') return board?.ideas || []
    if (key==='resolved') return jobs.filter(j=>j.notes.some(n=>n.kind==='blocker' && n.resolvedAt))
    if (key==='finished') return jobs.filter(job=>job.status==='done')
    return key ? jobs.filter(j=>j.notes.some(n=>n.kind===key)) : jobs
  }
  const visible = matching(filter)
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
    if (sound) ping(add)
    panel.choose(next)
  }
  function toggleSound() {
    localStorage.setItem('xray-sound',sound?'0':'1')
    if (!sound) ping(true)
    setSound(!sound)
  }
  return <>
    <Starfield/>
    <main>
      <header>
        <h1><span>X-Ray</span> Panel</h1>
        <div className="toolbar">
          <div className={'selected-count '+(selected.size?'on':'')}>{selected.size} selected</div>
          {selected.size>0 && <button className="ghost" disabled={offline||changing} onClick={()=>panel.choose([])}>Clear selection</button>}
          <button className={'ghost '+(sound?'active':'')} onClick={toggleSound}>Sound {sound?'on':'off'}</button>
        </div>
      </header>
      {board && <Projects key={'project-'+board.projectId} board={board} busy={busy} change={change}/>}
      <p className="hint">Drag cards to change status. Select jobs, wait for “Synced”, then ask your AI to read your selection. Approve proposed changes here.</p>
      {offline && <p className="error" role="alert">⚠ Panel offline. Displayed information may be outdated. Retrying…</p>}
      {error && <p className="error" role="alert">⚠ {error} <button className="ghost" onClick={panel.dismiss}>Dismiss</button></p>}
      {board && <Activity key={'activity-'+board.projectId} board={board} refresh={panel.refresh} saving={busy}/>}
      <nav className="filters" aria-label="Project views">
        {Object.entries(filters).map(([key,label])=>
          <button key={key} className={'filter '+key} aria-pressed={key===filter} onClick={()=>setFilter(key)}>
            {label} <b>{matching(key).length}</b>
          </button>)}
        <small role="status">{offline ? 'Offline' : busy ? 'Saving…' : !board ? 'Loading…' : error ? 'Check selection' : '✓ Synced'}</small>
      </nav>
      {filter==='idea' && board
        ? <Ideas key={board.projectId} board={board} busy={busy} change={change}/>
        : <div className="columns" inert={!!(offline||changing)}>
        {(filter==='finished' && !drag ? ['done'] : statuses).map(status=>{
          const list=visible.filter(j=>j.status===status)
          const n=list.filter(j=>selected.has(j.id)).length
          return <section key={status} className={'col '+status+(target===status?' drop-target':'')}
            onDragOver={e=>{if(accepts(status)){e.preventDefault();e.dataTransfer.dropEffect='move';setTarget(status)}}}
            onDragLeave={e=>{if(!e.currentTarget.contains(e.relatedTarget))setTarget('')}}
            onDrop={e=>drop(e,status)}>
            <div className="col-head">
              <label className="check">
                <input type="checkbox" checked={n>0&&n===list.length} disabled={!list.length}
                  ref={el=>{if(el)el.indeterminate=n>0&&n<list.length}}
                  onChange={()=>toggle(list.map(j=>j.id))} aria-label={'Select visible '+status}/>
                <span className="box"/>
              </label>
              <h2>{status}</h2><span className="pill">{list.length}</span>
            </div>
            {list.map(job=><JobCard key={job.id} job={job} statuses={statuses} action={action} busy={busy}
              onDragStart={e=>startDrag(e,job)} onDragEnd={endDrag} checked={selected.has(job.id)}
              onToggle={id=>toggle([id])} now={now} selectedAt={selected.has(job.id)?job.selectedAt:null}/>)}
            {!list.length && <div className="empty">{!board?'Waiting for jobs…':filter?'No matching jobs':'No jobs yet'}</div>}
          </section>
        })}
      </div>}
    </main>
  </>
}
