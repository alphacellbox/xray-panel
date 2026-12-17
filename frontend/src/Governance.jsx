import { useRef, useState } from 'react'

const labels = {
  strict: 'Require job links for unlinked sessions',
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
  const [session,setSession]=useState('')
  const [job,setJob]=useState('')
  const data=board.governance
  const local=tab==='local'
  const links=tab==='sessions'
  const active=board.jobs.filter(j=>j.status==='inprogress')
  function select(scope) {
    setTab(scope)
    setDraft({rules:data[scope],version:data[scope+'Version'],base:data.global,bindings:data.bindings})
    setSession('')
    setJob('')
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
  const binding=draft.bindings?.find(b=>b.session===session)
  return <>
    <button className="ghost governance" disabled={busy} onClick={()=>{select('global'); dialog.current.showModal()}}>AI Governance</button>
    <dialog ref={dialog} className="access-dialog gov" aria-label="AI Governance">
      <h2>AI Governance</h2>
      <p>Execution rules for connected harnesses · {board.projects.find(p=>p.id===board.projectId)?.name}</p>
      <div className="modes">{Object.entries({global:'Global',local:'This project',sessions:'Sessions'}).map(([key,label])=>
        <button key={key} className="ghost" aria-pressed={tab===key} onClick={()=>select(key)}>{label}</button>)}</div>
      {links ? <>
        <p>Approve a job with a session code to link it automatically. Pause keeps the link. Return the job to Inprogress to resume it. Revoke removes access.</p>
        {draft.bindings.map(b=><div key={b.session} className="gov-row"><code>{b.session}</code>
          {b.job ? <><span>#{b.job} · {board.jobs.find(j=>j.id===b.job)?.status==='inprogress'?'Active':'Suspended'}</span><button disabled={busy} onClick={()=>save({session:b.session,version:b.revision,job:null})}>Revoke</button></> : <span>Stopped</span>}</div>)}
        <label>Manual link · Session code<input value={session} placeholder="codex-…" onChange={e=>setSession(e.target.value.trim())}/></label>
        <label>Active job<select value={job} onChange={e=>setJob(e.target.value)}>
          <option value="">Choose an inprogress job</option>
          {active.map(j=><option key={j.id} value={j.id}>#{j.id} · {j.title}</option>)}</select></label>
        <small>One project per session. A revoked session needs a new approval or manual link.</small>
      </> : draft.rules && <>
        <p>{local?'Inherit global settings or override individual rules.':'Applies across projects unless overridden.'} Unlinked sessions need strict mode for action restrictions. Linked sessions always require a live job.</p>
        {Object.entries(labels).map(([key,label])=><label className="gov-row" key={key}>{label}
          {local ? <select value={draft.rules[key]??''} onChange={e=>field(key,e.target.value===''?undefined:e.target.value==='true')}>
            <option value="">Inherit · {draft.base[key]?'On':'Off'}</option><option value="true">On</option><option value="false">Off</option></select>
            : <input type="checkbox" checked={draft.rules[key]} onChange={e=>field(key,e.target.checked)}/>}
        </label>)}
        <label>Additional instructions · shared with connected agents<textarea rows={3} placeholder="Leave out secrets" value={draft.rules.instructions??''} onChange={e=>field('instructions',e.target.value)}/></label>
        <small>Discussion stays available. Stopped sessions cannot run actions. If checks fail, managed tools stop. Instructions guide the model. Completion reports record claims and do not prove them.</small>
      </>}
      {error && <p role="alert">{error}</p>}
      <div className="actions"><button className="ghost" onClick={()=>dialog.current.close()}>Cancel</button>
        <button disabled={busy || (links && (!job || !/^(codex|claude|opencode)-[a-f0-9]{16}$/.test(session)))}
          onClick={()=>save(links?{session,job:Number(job),version:binding?.revision??0}:{scope:tab,version:draft.version,rules:draft.rules})}>
          {links?'Link session':'Save rules'}</button></div>
    </dialog>
  </>
}
