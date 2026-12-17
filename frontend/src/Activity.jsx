import { useEffect, useRef, useState } from 'react'
import { request } from './panel'

import { statusLabel } from './status'
import { names } from './notices'

const time = t => new Date(t).toLocaleString()

function Snapshot({ data }) {
  if (!data) return null
  if (Array.isArray(data)) return <p>Selection · {data.map(id=>'#'+id).join(', ') || 'Empty'}</p>
  return <>
    {data.name && <strong>{data.name}</strong>}
    {data.destination && <strong>Move to {data.destination}</strong>}
    {data.text && !data.kind && <p>{data.text}</p>}
    {data.ideaId && <small>Idea #{data.ideaId} · {data.state}</small>}
    {data.id && <small>#{data.id} {data.currentTitle}</small>}
    {data.title && <strong>{data.title}</strong>}
    {data.status==='backlog' ? <div>Move to Backlog</div> : data.status && <div>Status · {statusLabel(data.status)}</div>}
    {data.verify && <p>Verification · {data.verify}</p>}
    {data.discoveries && <p>Discoveries · {data.discoveries}</p>}
    {data.plan && <p>{data.plan}</p>}
    {data.kind && <p>{data.kind} {data.blockerId && ' · blocker #'+data.blockerId} · {data.text}</p>}
    {data.noteText && <p>#{data.blockerId || data.workaroundId} · {data.noteText}</p>}
    {data.outcome && <p>Outcome · {data.outcome}</p>}
    {data.resolution && <p>Resolution · {data.resolution}</p>}
    {data.ids && <Snapshot data={data.ids}/>}
    {data.notes?.map(n=><p key={n.id}>#{n.id} · {n.kind} · {n.text}
      {n.blockerId && ' · B-'+n.blockerId}{n.outcome && ' · '+n.outcome}{n.resolution && ' · Resolved · '+n.resolution}</p>)}
  </>
}

export default function Activity({ board, refresh, saving, announce, onApproved }) {
  const [open, setOpen] = useState(false)
  const [history, setHistory] = useState([])
  const [more, setMore] = useState(false)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  useEffect(()=>{
    if(error) announce([{title:'Panel alert',detail:error,tone:'danger'}])
  },[error,announce])
  const serial = useRef(0)
  async function load(projectId,cursor) {
    const ticket = ++serial.current
    try {
      const entries = await request('/history?projectId='+projectId + (cursor ? '&before=' + cursor : ''))
      if (ticket !== serial.current) return
      setHistory(old => cursor ? [...old,...entries] : entries)
      setMore(entries.length === 30)
    } catch { setError('History could not be loaded. Reopen it to retry.') }
  }
  useEffect(() => {
    if (!open) return
    const timer = setTimeout(() => load(board.projectId), 0)
    return () => clearTimeout(timer)
  }, [open, board.revision, board.projectId])

  async function act(path, description, source, operation, destination) {
    if (busy || !window.confirm(description)) return
    setError(''); setBusy(true); setMessage('')
    try {
      const result=await request(path, 'POST')
      if(source && result) onApproved(result,source,operation,destination)
      if(path.includes('/undo')) announce([{title:'Change undone',detail:'Previous state restored',tone:'info'}])
      if(path.endsWith('reject')) announce([{title:'Request declined',detail:'No changes applied',tone:'quiet'}])
      setMessage(path.endsWith('reject') ? 'Request declined.' : 'Change saved to history.')
    } catch (e) {
      setError(e.status === 409 ? 'That request is outdated. Decline it and ask for a fresh proposal.' :
        'Action could not be confirmed. Check the board and history before retrying.')
    } finally { await refresh(true); setBusy(false) }
  }
  const byId=new Map(board.jobs.map(job=>[job.id,job]))
  return <aside className="activity" aria-label="Board activity">
    <div className="activity-head">
      <span className={board.pending.length ? 'waiting' : ''}>{board.pending.length ? '● '+board.pending.length+' awaiting approval' : '✓ No pending changes'}</span>
      <button className="ghost" aria-expanded={open} onClick={()=>setOpen(!open)}>↶ {open ? 'Hide history' : 'History & undo'}</button>
    </div>
    {message && <p role="status">{message}</p>}
    {error && <p className="error" role="alert">⚠ {error} <button className="ghost" onClick={()=>setError('')}>Dismiss</button></p>}
    {board.pending.map(p=>{
      const uncovered=p.operation==='update_job_status' && p.args.status==='done'
        ? byId.get(p.args.id)?.uncoveredBlockerIds || [] : []
      return <details key={p.id} className="entry pending">
      <summary>#{p.id} · {names[p.operation]}{p.args.session?' + link session':''} · {p.args.currentTitle || p.args.title || p.args.name || p.args.text ||  'Selected jobs'} <small>{p.actor} · {time(p.createdAt)}</small></summary>
      <Snapshot data={p.args}/>
      {uncovered.length>0 && <p role="status" className="waiting">
        Done unavailable. Resolve or add a Partial or Successful workaround for {uncovered.map(id=>'B-'+String(id).padStart(2,'0')).join(', ')}.
      </p>}
      {p.args.session && <p className="waiting" style={{overflowWrap:'anywhere'}}>
        <strong>Approval links this session</strong> · <code>{p.args.session}</code>
        {p.args.previousJob && p.args.previousJob!==p.args.id && <> · replaces job #{p.args.previousJob}</>}
        <br/>Check the code matches the requesting chat. Work can run only while this job is Inprogress.
      </p>}
      <div className="actions">
        {p.operation==='move_job' ? <span>Moving jobs is no longer available.</span> : <button className={'ghost '+(p.operation.startsWith('delete_')?'danger':'accept')} disabled={busy||saving||uncovered.length>0}
          onClick={e=>act('/requests/'+p.id+'/approve','Approve request #'+p.id+' — '+names[p.operation]+'?',e.currentTarget.closest('details').getBoundingClientRect(),p.operation,p.args.status)}>Approve</button>}
        <button className="ghost" disabled={busy||saving} onClick={()=>act('/requests/'+p.id+'/reject','Decline request #'+p.id+'?')}>Decline</button>
      </div>
    </details>})}
    {open && <div className="history">
      <p>Approved changes and undo actions. Client names are self-reported.</p>
      {!history.length && <p>No recorded changes yet.</p>}
      {history.map(h=><details className="entry" key={h.id}>
        <summary>{names[h.operation]} · {h.before?.ideaId ? `#${h.before.ideaId} ${h.before.text}` : h.jobId ? '#'+h.jobId+' '+(h.after?.title||h.before?.title||'') : 'Selection'} <small>{h.actor} · {time(h.createdAt)}{h.requestId && ` · request #${h.requestId}`}</small></summary>
        <div className="compare">
          <div><b>Before</b>{h.before ? <Snapshot data={h.before}/> : '—'}</div>
          <div><b>After</b>{h.after ? <Snapshot data={h.after}/> : '—'}</div>
        </div>
        {h.canUndo && <button className="ghost" disabled={busy||saving} onClick={()=>act('/history/'+h.id+'/undo','Undo '+names[h.operation]+'? '+(h.operation==='create_job'?'This removes the job.':''))}>Undo change</button>}
      </details>)}
      {more && <button className="ghost" onClick={()=>load(board.projectId,history.at(-1).id)}>Older changes</button>}
    </div>}
  </aside>
}
