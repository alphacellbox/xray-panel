import { useEffect, useRef, useState } from 'react'
import { request } from './panel'

const names = {add_blocker:'Add blocker',add_workaround:'Add workaround',resolve_blocker:'Resolve blocker',
  update_workaround:'Update workaround',create_project:'Create project', move_job:'Move job', add_idea:'Add idea',create_job:'Create job', edit_job:'Edit job', update_job_status:'Change status',
  delete_job:'Delete job', clear_selection:'Clear selection', add_job_note:'Add note', undo:'Undo'}
const time = t => new Date(t).toLocaleString()

function Snapshot({ data }) {
  if (!data) return null
  if (Array.isArray(data)) return <p>Selection · {data.map(id=>'#'+id).join(', ') || 'Empty'}</p>
  return <>
    {data.name && <strong>{data.name}</strong>}
    {data.destination && <strong>Move to {data.destination}</strong>}
    {data.text && !data.kind && <p>{data.text}</p>}
    {data.id && <small>#{data.id} {data.currentTitle}</small>}
    {data.title && <strong>{data.title}</strong>}
    {data.status && <div>Status · {data.status==='running'?'inprogress':data.status}</div>}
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

export default function Activity({ board, refresh, saving }) {
  const [open, setOpen] = useState(false)
  const [history, setHistory] = useState([])
  const [more, setMore] = useState(false)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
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

  async function act(path, description) {
    if (busy || !window.confirm(description)) return
    setError(''); setBusy(true); setMessage('')
    try {
      await request(path, 'POST')
      setMessage(path.endsWith('reject') ? 'Request declined.' : 'Change saved to history.')
    } catch (e) {
      setError(e.status === 409 ? 'That request is outdated. Decline it and ask for a fresh proposal.' :
        'Action could not be confirmed. Check the board and history before retrying.')
    } finally { await refresh(true); setBusy(false) }
  }
  return <aside className="activity" aria-label="Board activity">
    <div className="activity-head">
      <span className={board.pending.length ? 'waiting' : ''}>{board.pending.length ? '● '+board.pending.length+' awaiting approval' : '✓ No pending changes'}</span>
      <button className="ghost" aria-expanded={open} onClick={()=>setOpen(!open)}>↶ {open ? 'Hide history' : 'History & undo'}</button>
    </div>
    {message && <p role="status">{message}</p>}
    {error && <p className="error" role="alert">⚠ {error} <button className="ghost" onClick={()=>setError('')}>Dismiss</button></p>}
    {board.pending.map(p=><details key={p.id} className="entry pending">
      <summary>#{p.id} · {names[p.operation]} · {p.args.currentTitle || p.args.title || p.args.name || p.args.text ||  'Selected jobs'} <small>{p.actor} · {time(p.createdAt)}</small></summary>
      <Snapshot data={p.args}/>
      <div className="actions">
        {p.operation==='move_job' ? <span>Moving jobs is no longer available.</span> : <button className={'ghost '+(p.operation==='delete_job'?'danger':'accept')} disabled={busy||saving}
          onClick={()=>act('/requests/'+p.id+'/approve','Approve request #'+p.id+' — '+names[p.operation]+'?')}>Approve</button>}
        <button className="ghost" disabled={busy||saving} onClick={()=>act('/requests/'+p.id+'/reject','Decline request #'+p.id+'?')}>Decline</button>
      </div>
    </details>)}
    {open && <div className="history">
      <p>Approved changes and undo actions. Client names are self-reported.</p>
      {!history.length && <p>No recorded changes yet.</p>}
      {history.map(h=><details className="entry" key={h.id}>
        <summary>{names[h.operation]} · {h.jobId ? '#'+h.jobId+' '+(h.after?.title||h.before?.title||'') : 'Selection'} <small>{h.actor} · {time(h.createdAt)} · request #{h.requestId}</small></summary>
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
