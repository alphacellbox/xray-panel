import {useRef,useState} from 'react'
import {doneProgress} from './doneProgress'
import './Gaps.css'

const levels=['high','medium','low']
const estimate=n=>n==null?'Unmeasured':`${n}% estimate`
const time=s=>new Date(s).toLocaleString()
const gapLabel=g=>`#${g.id} · ${g.importance} · ${g.text} (${g.decision}${g.linkedJobId?' → job #'+g.linkedJobId:''})`

function averageLabel(average){
  if(average>0 && average<0.1)return '<0.1%'
  if(average>99.9 && average<100)return '>99.9%'
  return `${Math.round(average*10)/10}%`
}

export function DoneProgress({jobs}){
  const {measured,unmeasured,open,sum,average}=doneProgress(jobs)
  const label=average==null ? (unmeasured ? 'Unmeasured' : 'No Done jobs') : averageLabel(average)
  return <div className="done-progress">
    <div className="done-progress-heading">Overall progress <strong>{label}</strong></div>
    {average!=null && <div className="estimate-track" role="progressbar" aria-label="Overall progress for Done jobs"
      aria-valuenow={average} aria-valuetext={label}><div style={{width:`${average}%`}}/></div>}
    <div className="done-progress-counts">
      <span>{measured} measured</span><span>{unmeasured} unmeasured</span>
      <span className={open?'has-gaps':''}>{open} open gap{open===1?'':'s'}</span>
    </div>
    <details>
      <summary>How it’s calculated</summary>
      {average!=null && <p>{sum} ÷ {measured} = {label}</p>}
      <p>Each measured Done job in this project counts equally. Card estimates already include gap penalties. Unmeasured jobs contribute only to the counts. Filters don’t change the average. Archived jobs are excluded.</p>
    </details>
  </div>
}

export function Progress({job}){
  const p=job.progress
  if(!p)return null
  const gaps=p.gaps||[]
  const summary=[estimate(p.estimate),p.reason,p.counted,p.updatedAt && time(p.updatedAt),...gaps.map(gapLabel)].filter(Boolean).join('\n')
  return <details className="job-progress" onClick={e=>e.stopPropagation()}>
    <summary title={summary}>
      <span>{estimate(p.estimate)}</span> <span>{p.open||0} open gap{p.open===1?'':'s'}</span>
      <div className="estimate-track" aria-hidden="true"><div style={{width:`${p.estimate??0}%`}}/></div>
      {p.counted && <small>{p.counted}</small>}
      {gaps.filter(g=>g.measured && g.decision==='open').map(g=><small key={g.id}> · {g.measured}</small>)}
    </summary>
    <p>{p.reason || 'No model estimate yet.'} {p.updatedAt && time(p.updatedAt)}</p>
    {p.percent!=null && <p>Model estimate: {p.percent}% · Penalty: {p.penalty} points</p>}
    {gaps.map(g=><div key={g.id} className="entry">{gapLabel(g)}<small>{g.reason} · {g.evidence} {g.measured}</small>
      <small>{g.createdBy} · {time(g.createdAt)}</small>{g.decisionReason && <small>{g.decisionReason} · {time(g.decidedAt)}</small>}</div>)}
    <strong>Estimate history</strong>
    {p.history?.slice().reverse().map((h,i)=><div className="entry" key={i}>{estimate(h.previous)} → {estimate(h.estimate)} · {h.why}<small>{h.counted} · {time(h.updatedAt)} · {h.actor}</small></div>)}
  </details>
}

function GapDecision({gap,change,busy}){
  return <form className="gap-item" onSubmit={e=>{
    e.preventDefault()
    const data=new FormData(e.currentTarget)
    change({action:'decide_gap',id:gap.jobId,gapId:gap.id,decision:data.get('decision'),reason:data.get('reason')})
  }}>
    <b data-level={gap.importance}>#{gap.id} · {gap.importance} · Job #{gap.jobId}</b>
    <p>{gap.text}</p><small>{gap.reason} · {gap.evidence} · {gap.measured}</small>
    <small>{gap.createdBy} · {time(gap.createdAt)}</small>
    <div className="actions">
      <select name="decision" aria-label="Decision"><option value="accepted">Accept</option><option value="dropped">Drop</option><option value="moved">Turn into job</option></select>
      <input name="reason" aria-label="Decision reason" placeholder="Decision reason" required pattern=".*\S.*" maxLength={4000}/>
      <button disabled={busy}>Save decision</button>
    </div>
  </form>
}

export function GapView({board,change,busy}){
  const dialog=useRef(null)
  const [message,setMessage]=useState('')
  const [level,setLevel]=useState(''),[reason,setReason]=useState(''),[job,setJob]=useState('')
  const gaps=Object.values(board.progress).flatMap(p=>p.gaps).filter(g=>g.decision==='open')
    .sort((a,b)=>levels.indexOf(a.importance)-levels.indexOf(b.importance)||a.id-b.id)
  const jobs=[...board.jobs,...board.archived]
  const visible=gaps.filter(g=>(!level||g.importance===level)&&(!reason||g.reason===reason)&&(!job||String(g.jobId)===job))
  async function save(fields){
    setMessage('')
    if(fields.action==='weights' && !(fields.low<fields.medium && fields.medium<fields.high)){
      setMessage('Choose increasing penalties: low < medium < high.');return
    }
    const ok=await change('/gaps',{revision:board.revision,...fields})
    setMessage(ok?'Saved.':'Could not save. Review the refreshed board and try again.')
    if(ok && fields.action==='decide_gap'){setJob('');setReason('');setLevel('')}
  }
  const imports=jobs.flatMap(j=>(j.notes||[]).filter(n=>n.id!=null && n.text?.startsWith('GAP:') && !board.progress[j.id]?.gaps.some(g=>g.sourceNote===String(n.id))).map(n=>({job:j.id,n})))
  return <>
    <button className="filter gap-filter" onClick={()=>dialog.current.showModal()}>Open gaps <b>{gaps.length}</b></button>
    <dialog className="gap-view" aria-label="Open gaps" ref={dialog}>
      <div className="activity-head"><h2>Open gaps · Project #{board.projectId}</h2><button onClick={()=>dialog.current.close()}>Close</button></div>
      <div className="actions">
        <select aria-label="Importance" value={level} onChange={e=>setLevel(e.target.value)}><option value="">All importance</option>{levels.map(v=><option key={v}>{v}</option>)}</select>
        <select aria-label="Job" value={job} onChange={e=>setJob(e.target.value)}><option value="">All jobs</option>{[...new Set(gaps.map(g=>g.jobId))].map(id=><option key={id} value={id}>#{id} {jobs.find(j=>j.id===id)?.title || 'Deleted job'}</option>)}</select>
        <select aria-label="Reason" value={reason} onChange={e=>setReason(e.target.value)}><option value="">All reasons</option>{[...new Set(gaps.map(g=>g.reason))].map(v=><option key={v}>{v}</option>)}</select>
      </div>
      {message && <p role="status">{message}</p>}
      {visible.map(g=><GapDecision key={g.id} gap={g} change={save} busy={busy}/>)}
      {!visible.length && <p>No matching open gaps.</p>}
      <details><summary>Penalty settings · percentage points</summary>
        <form key={JSON.stringify(board.gapWeights)} className="actions" onSubmit={e=>{
          e.preventDefault();const data=new FormData(e.currentTarget)
          save({action:'weights',...Object.fromEntries(levels.map(k=>[k,Number(data.get(k))]))})
        }}>
          {['low','medium','high'].map(k=><label key={k}>{k} <input type="number" min="0" max="100" required name={k} defaultValue={board.gapWeights[k]}/></label>)}
          <button disabled={busy}>Save weights</button>
        </form><p>Low must be less than medium, and medium less than high. Open gaps cap estimates at 99%.</p>
      </details>
      {imports.length>0 && <details><summary>Import GAP: notes · medium importance</summary>{imports.map(({job,n})=><p key={`${job}-${n.id}`}>#{job} · {n.text} <button disabled={busy} onClick={()=>save({action:'import',id:job,sourceNote:String(n.id)})}>Import</button></p>)}</details>}
    </dialog>
  </>
}
