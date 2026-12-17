import { useRef, useState } from 'react'

const labels={
  create_job:'Create jobs',edit_job:'Edit job text',update_job_status:'Move jobs',delete_job:'Delete jobs',
  add_job_note:'Add general notes',add_blocker:'Add blockers',add_workaround:'Add workarounds',
  update_workaround:'Edit outcomes',resolve_blocker:'Resolve blockers',clear_selection:'Clear selection',
  add_idea:'Add ideas',archive_idea:'Archive ideas',restore_idea:'Restore ideas',delete_idea:'Delete ideas',create_project:'Create projects'
}
const modes=['Ask each time','Custom','Full']

export default function Permissions({board,busy,change}) {
  const dialog=useRef(null)
  const {aiActions,actionOptions,projects,projectId}=board
  const current=!aiActions.length?0:aiActions.length===actionOptions.length?2:1
  const [mode,setMode]=useState(current)
  const [checked,setChecked]=useState(aiActions)
  const [revision,setRevision]=useState(board.permissionRevision)
  const [error,setError]=useState('')
  function open(){
    setMode(current)
    setChecked(aiActions)
    setRevision(board.permissionRevision)
    setError('')
    dialog.current.showModal()
  }
  async function save(){
    const actions=mode===0?[]:mode===2?actionOptions:checked
    if(await change('/ai-permissions',{actions,permissionRevision:revision}))dialog.current?.close()
    else setError('Could not save. Close and reopen to review the current settings.')
  }
  return <>
    <button className={'ghost access mode-'+current} disabled={busy} onClick={open}>
      AI permissions · {modes[current]}</button>
    <dialog className="access-dialog" ref={dialog} aria-label="AI permissions">
      <h2>AI permissions</h2>
      <p>All MCP clients · {projects.find(p=>p.id===projectId)?.name} · while this project is active</p>
      <div className="modes">{modes.map((title,i)=>
        <button key={title} className="ghost" aria-pressed={mode===i} onClick={()=>setMode(i)}>{title}</button>)}</div>
      <p>{['Review every change before it applies.','Checked actions apply immediately. All others need approval.',
        'All MCP actions apply immediately, including recoverable job and idea deletion.'][mode]}</p>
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
