import { useLayoutEffect, useRef } from 'react'
import { statusLabel } from './status'
import { JobArticle, JobControls, JobIdeas, JobNotes, ParkJob, OverviewControls } from './JobCard'
import { ActivitySummary, ActivityDetails, PlanEditor } from './JobActivity'
import { Progress } from './Gaps'
import './JobZoom.css'

export default function JobZoom({job,editor,action,busy,now,canArchive,openMove,zoom,close,error,children,overview}) {
  const dialog=useRef(null)
  useLayoutEffect(()=>{
    const view=dialog.current
    const root=document.getElementById('root')
    const scale=root.style.getPropertyValue('--panel-zoom')
    const top=zoom.trigger.getBoundingClientRect().top
    view.showModal()
    return ()=>{
      view.close()
      const origin=zoom.trigger.isConnected ? zoom.trigger : document.querySelector(`[data-job="${zoom.id}"]`)
      origin?.focus({preventScroll:true})
      if (origin && root.style.getPropertyValue('--panel-zoom') !== scale) {
        window.scrollBy({top:origin.getBoundingClientRect().top-top,behavior:'instant'})
      } else window.scrollTo({left:zoom.x,top:zoom.y,behavior:'instant'})
    }
  },[zoom])

  const fields={job,editor,action,busy}
  return <dialog ref={dialog} className="job-zoom" aria-labelledby="zoom-title" data-status={job.status}
    onCancel={e=>{e.preventDefault();close()}}>
    <div className="job-zoom__bar">
      <strong>Job #{job.id}</strong>
      <span className="job-zoom__status">{job.archived && 'Archived · '}{statusLabel(job.status)}</span>
      <button type="button" className="ghost" onClick={close} aria-keyshortcuts="Escape">
        <svg width="16" height="16" viewBox="0 0 16 16" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true"><path d="m3 3 10 10M13 3 3 13"/></svg>
        Close
      </button>
    </div>
    <JobArticle job={job} openMove={openMove} className="job-zoom__body">
      {overview && <div className="overview-project">{job.projectName}</div>}
      <h2 id="zoom-title">{job.title}</h2>
      {job.updatedAt && <small>Updated {new Date(job.updatedAt).toLocaleString()}</small>}
      {(job.offline || error) && <p className="error" role="alert">{job.offline ? 'Panel offline. Displayed information may be outdated.' : error}</p>}
      <div className="actions job-zoom__actions">
        {overview && <OverviewControls {...fields}/>}
        <ParkJob job={job} busy={busy} action={action}/>
        {canArchive && <JobControls job={job} busy={busy} action={action} openMove={openMove}/>}
      </div>
      <div className="job-zoom__columns">
        <div>
          <section aria-label="Plan">
            <h3>{editor.draft ? 'Saved plan' : 'Plan'}</h3>
            <p className="job-card__detail-text">{job.plan}</p>
            {job.activity && !job.archived && <div className="work-details"><PlanEditor {...fields}/></div>}
            {job.archived && editor.draft && <span className="work-warning">Unsaved draft · restore to edit</span>}
          </section>
          <JobIdeas job={job}/>
          <section aria-label="Notes and blockers">
            <h3>Notes &amp; blockers</h3>
            <JobNotes {...fields}/>
          </section>
        </div>
        <div>
          {job.progress && <section aria-label="Progress and gaps">
            <h3>Progress &amp; gaps</h3>
            <Progress job={job} zoomed/>
          </section>}
          {job.activity && <section aria-label="Activity and history">
            <h3>Activity &amp; history</h3>
            <ActivitySummary job={job} now={now}/>
            <ActivityDetails job={job} zoomed/>
          </section>}
        </div>
      </div>
    </JobArticle>
    {children}
  </dialog>
}
