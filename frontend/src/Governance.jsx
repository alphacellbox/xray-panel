import { useRef, useState } from 'react'

const labels = {
  strict: 'Require job approval for restricted actions',
  read: 'Allow file inspection before approval',
  edit: 'Require approval for edits',
  command: 'Require approval for commands',
  delegate: 'Require approval for delegation',
  verify: 'Require verification details for Done',
  discoveries: 'Require a discovery report for Done',
}

export default function Governance({ board, change, busy }) {
  const dialog = useRef(null)
  const [tab,setTab]=useState('global')
  const [draft,setDraft]=useState({})
  const [error,setError]=useState('')
  const data=board.governance
  const local=tab==='local'
  const active=board.jobs.filter(j=>j.status==='inprogress')
  function select(scope) {
    setTab(scope)
    setDraft({rules:data[scope],version:data[scope+'Version'],base:data.global})
    setError('')
  }
  function field(key,value) {
    const rules={...draft.rules}
    if(value===undefined) delete rules[key]
    else rules[key]=value
    setDraft({...draft,rules})
  }
  async function save(payload) {
    if(await change('/governance',payload))dialog.current.close()
    else setError('Could not save. Reopen to check the current rules, project and job.')
  }
  return <>
    <button className="ghost governance" disabled={busy} onClick={()=>{select('global'); dialog.current.showModal()}}>AI Governance</button>
    <dialog ref={dialog} className="access-dialog gov" aria-label="AI Governance">
      <h2>AI Governance</h2>
      <p>Execution rules for connected harnesses · {board.projects.find(p=>p.id===board.projectId)?.name}</p>
      <div className="modes">{Object.entries({global:'Global',local:'This project'}).map(([key,label])=>
        <button key={key} className="ghost" aria-pressed={tab===key} onClick={()=>select(key)}>{label}</button>)}</div>
      {draft.rules && <>
        <p>{local?'Inherit global settings or override individual rules.':'Applies across projects unless overridden.'}</p>
        {Object.entries(labels).map(([key,label])=><label className="gov-row" key={key}>{label}
          {local ? <select value={draft.rules[key]??''} onChange={e=>field(key,e.target.value===''?undefined:e.target.value==='true')}>
            <option value="">Inherit · {draft.base[key]?'On':'Off'}</option><option value="true">On</option><option value="false">Off</option></select>
            : <input type="checkbox" checked={draft.rules[key]} onChange={e=>field(key,e.target.checked)}/>}
        </label>)}
        <label>Additional instructions · shared with connected agents<textarea rows={3} placeholder="Leave out secrets" value={draft.rules.instructions??''} onChange={e=>field('instructions',e.target.value)}/></label>
        <small>Pause stops work. Revoked jobs require a new Inprogress approval.</small>
        {active.map(j=><div className="gov-row" key={j.id}>#{j.id} · {j.title}
          {board.approvedJobs?.includes(j.id)
            ? <button disabled={busy} onClick={()=>save({revokeJob:j.id,version:board.revision})}>Revoke</button>
            : <span>Approval required</span>}</div>)}
      </>}
      {error && <p role="alert">{error}</p>}
      <div className="actions"><button className="ghost" onClick={()=>dialog.current.close()}>Cancel</button>
        <button disabled={busy} onClick={()=>save({scope:tab,version:draft.version,rules:draft.rules})}>Save rules</button></div>
    </dialog>
  </>
}
