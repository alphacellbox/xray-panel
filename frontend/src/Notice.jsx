import { useRef } from 'react'
import './Notice.css'

export function AlertSettings({recent,feedError,volume,configureVolume,mode,configureMode,desktop,toggleDesktop}) {
  const dialog=useRef(null)
  return <>
    <button className="ghost" onClick={()=>dialog.current.showModal()}>Alerts{feedError?' · Retrying':recent.length?` · ${recent.length}`:''}</button>
    <dialog className="alert-settings" ref={dialog} aria-label="Alerts for all projects">
      <div className="activity-head"><strong>Alerts · All projects</strong>
        <button className="ghost" onClick={()=>dialog.current.close()}>Close</button></div>
      <label>Play sounds for <select value={mode} onChange={e=>configureMode(e.target.value)}>
        <option value="both">All activity</option><option value="approvals">Approvals only</option><option value="updates">Other updates only</option>
      </select></label>
      <label>Volume · {volume}% <input type="range" min="0" max="100" value={volume} onChange={e=>configureVolume(Number(e.target.value))}/></label>
      <button className="ghost" disabled={!window.Notification} aria-pressed={desktop} onClick={toggleDesktop}>
        Desktop alerts: {!window.Notification?'Unavailable':desktop?'On':'Off'}</button>
      <p>When this tab is hidden or minimized. Keep the panel open.</p>
      <h3>Recent activity</h3>
      {feedError && <p role="alert">Alert feed unavailable. Retrying…</p>}
      {!recent.length && <p>New updates will appear here.</p>}
      {recent.map(e=><div className="entry" key={e.id}>
        <b>{e.project}</b>{e.title}{e.detail && ` · ${e.detail}`}<small>{new Date(e.createdAt).toLocaleString()}</small>
      </div>)}
    </dialog>
  </>
}

export function Notice({notice,dismiss}) {
  return <div className="notice-layer" aria-live="polite" aria-atomic="true">
    {notice && <div key={notice.key} className={'ocean-notice tone-'+notice.tone+(notice.leaving?' leaving':'')}>
      <div className="ocean-symbol" aria-hidden="true">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round">
          {notice.tone==='danger'?<path d="M12 6v8m0 4v.1"/>:notice.tone==='good'?<path d="m5 12 5 5 9-10"/>:
            notice.tone==='waiting'?<path d="M5 16h14l-2-3V9a5 5 0 0 0-10 0v4l-2 3m5 3q2 2 4 0"/>:
              [7,12,17].map(y=><path key={y} d={'M3 '+y+'q4 -4 9 0t9 0'}/>)}
        </svg>
      </div>
      <div className="ocean-copy">{notice.project && <small key={notice.id}>{notice.project}</small>}<strong>{notice.title}</strong><span>{notice.detail}</span></div>
      {notice.count>1 && <b aria-label={notice.count+' updates'}>+{notice.count-1}</b>}
      <button aria-label="Dismiss notification" onClick={dismiss}>×</button>
      <i key={notice.time} style={{animationDuration:notice.duration+'ms'}}/>
    </div>}
  </div>
}
