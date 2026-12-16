import './Notice.css'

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
      <div className="ocean-copy"><strong>{notice.title}</strong><span>{notice.detail}</span></div>
      {notice.count>1 && <b aria-label={notice.count+' updates'}>+{notice.count-1}</b>}
      <button aria-label="Dismiss notification" onClick={dismiss}>×</button>
      <i key={notice.time} style={{animationDuration:notice.duration+'ms'}}/>
    </div>}
  </div>
}
