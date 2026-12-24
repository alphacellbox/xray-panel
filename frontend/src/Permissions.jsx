import { useRef, useState } from 'react'

const labels={
  report_job_activity:'Automatically report tool categories',
  add_gap:'Record gaps',set_job_progress:'Set progress estimates',
  create_job:'Create jobs',edit_job:'Edit job text',update_job_status:'Change job status',delete_job:'Delete jobs',
  add_job_note:'Add general notes and task ideas',add_blocker:'Add blockers',add_workaround:'Add workarounds',
  update_workaround:'Edit outcomes',resolve_blocker:'Resolve blockers',
  add_idea:'Add ideas',archive_idea:'Archive ideas',restore_idea:'Restore ideas',delete_idea:'Delete ideas',create_project:'Create projects'
}
const modes=['Ask each time','Custom','Full']

export default function Permissions({board,busy,change}) {
  const dialog=useRef(null)
  const {aiActions,actionOptions,projects,projectId}=board
  const current=!aiActions.length?0:aiActions.length===actionOptions.length?2:1
  const [mode,setMode]=useState(current)
  const [checked,setChecked]=useState(aiActions)
  const [auto,setAuto]=useState(board.autoMode===true)
  const [revision,setRevision]=useState(board.permissionRevision)
  const [error,setError]=useState('')
  function open(){
    setMode(current)
    setChecked(aiActions)
    setAuto(board.autoMode===true)
    setRevision(board.permissionRevision)
    setError('')
    dialog.current.showModal()
  }
  async function save(){
    const actions=mode===0?[]:mode===2?actionOptions:checked
    if(await change('/ai-permissions',{actions,autoMode:auto,permissionRevision:revision}))dialog.current?.close()
    else setError('Could not save. Close and reopen to review the current settings.')
  }
  return <>
    <button className={'ghost access mode-'+current} disabled={busy} onClick={open}>
      AI permissions · {modes[current]}{board.autoMode?' · Auto on':''}</button>
    <dialog className="access-dialog" ref={dialog} aria-label="AI permissions">
      <h2>AI permissions</h2>
      <p>All MCP clients · {projects.find(p=>p.id===projectId)?.name} · applies even when viewing another project</p>
      <div className="access-grid">
        <label><input type="checkbox" role="switch" checked={auto} onChange={e=>setAuto(e.target.checked)}/>
          <strong>Auto mode</strong> — automatically approve eligible starts{board.progress && ', gap decisions and GAP: note imports'}</label>
      </div>
      <p>With Auto on, an approved job keeps running when you or the AI change its plan. Editing a stopped job never starts it.</p>
      {board.progress && <p>With Auto off, you review each request to resolve, accept, drop or turn a gap into a job, or import a note, even with Full access. A linked job starts as Planned. The AI can request Inprogress separately.</p>}
      <p>Once a job is approved and running, the AI can post steps, milestones and failures without another approval.</p>
      <p>Board changes</p>
      <div className="modes">{modes.map((title,i)=>
        <button key={title} className="ghost" aria-pressed={mode===i} onClick={()=>setMode(i)}>{title}</button>)}</div>
      <p>{['Review board changes before they apply. Automatic tool reporting is off.',
        'Checked actions apply immediately. Unchecked board changes need approval. Tool categories are shared only when checked.',
        'All listed board actions apply immediately, including recoverable job and idea deletion. Auto mode stays separate. Automatic tool reporting is on.'][mode]}</p>
      {mode===1 && <div className="access-grid">{actionOptions.map(key=>
        <label key={key}><input type="checkbox" checked={checked.includes(key)}
          onChange={e=>setChecked(e.target.checked?[...checked,key]:checked.filter(k=>k!==key))}/>
          {labels[key] || key}</label>)}</div>}
      <small>Existing requests stay pending. Only you can change these settings.</small>
      {error && <p role="alert" className="error">{error}</p>}
      <div className="actions">
        <button className="ghost" onClick={()=>dialog.current.close()}>Cancel</button>
        <button className="ghost accept" disabled={busy} onClick={save}>Save permissions</button>
      </div>
    </dialog>
  </>
}
