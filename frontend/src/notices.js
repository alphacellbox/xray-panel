import { statusLabel } from './status.js'

export const names = {reopen_blocked:'Reopened · uncovered blocker',return_to_progress:'Returned to Inprogress · no open blockers',add_blocker:'Add blocker',add_workaround:'Add workaround',resolve_blocker:'Resolve blocker',
  add_gap:'Record gap',set_job_progress:'Update estimate',report_job_activity:'Report job activity',decide_gap:'Gap decision',gap_weights:'Penalty weights changed',
  update_workaround:'Update workaround',create_project:'Create project', move_job:'Move job', add_idea:'Add idea',create_job:'Create job', edit_job:'Edit job', update_job_status:'Change status',
  archive_job:'Archive job',restore_job:'Restore job',
  archive_idea:'Archive idea',restore_idea:'Restore idea',delete_idea:'Delete idea',
  delete_job:'Delete job', clear_selection:'Clear selection', add_job_note:'Add note', undo:'Undo'}

const index = list => new Map(list.map(item=>[item.id,item]))
const label = job => '#'+job.id+' · '+job.title

const alertNames={...names,selection:'Selection saved',permissions:'AI permissions changed',
  move_job:'Job moved to this project',
  rename_project:'Project renamed',delete_project:'Project deleted',restore_project:'Project restored',
  policy:'Project rules changed',global_policy:'Global rules changed',revoke:'Execution revoked',
  purge_job:'Job permanently deleted',purge_idea:'Idea permanently deleted',
  pending:'Approval needed',approved:'Request approved',rejected:'Request declined',
  create_job:'Job added',edit_job:'Job edited',update_job_status:'Job moved',add_job_note:'Note added',
  add_blocker:'Blocker added',resolve_blocker:'Blocker resolved',add_workaround:'Workaround added',
  update_workaround:'Workaround updated',add_idea:'Idea added',create_project:'Project created'}

export function projectAlert(row) {
  const {id,operation:op,detail,jobId,requestId,projectName,projectId,createdAt}=row
  const project=`${projectName} (#${projectId})`
  const decision=['pending','approved','rejected'].includes(op)
  const subject=[jobId && `Job #${jobId}`,row.title,requestId && `Request #${requestId}`].filter(Boolean)
  let title=alertNames[op] || op
  if(detail && decision)subject.push(names[detail] || detail)
  else if(detail && op==='update_job_status')title+=' to '+statusLabel(detail)
  else if(detail)subject.push(statusLabel(detail))
  const tone=op==='pending'?'waiting':op==='selection'?'quiet':
    ['blocked','blocker','failed'].includes(detail)||['add_blocker','revoke','rejected'].includes(op)?'danger':
    detail==='done'||['approved','resolve_blocker'].includes(op)?'good':op.includes('idea')?'idea':'info'
  return {id,project,createdAt,title,detail:subject.join(' · '),tone,approvalId:op==='pending'?requestId:null}
}

export function desktopAlert(event,host=window) {
  if(!host.document.hidden || host.Notification?.permission!=='granted' || !event.id)return
  try {
    const popup=new host.Notification(event.project,{body:[event.title,event.detail].filter(Boolean).join(' · '),
      tag:'xray-event-'+event.id,silent:true})
    popup.onclick=()=>{host.focus();popup.close()}
  } catch { /* A browser may expose Notification without desktop support. */ }
}

// Compare confirmed snapshots only. Polls never imply new activity by themselves.
export function changes(before,after) {
  if (!after || before===after) return []
  const events=[]
  function add(title,detail,tone='info'){events.push({title,detail,tone})}
  const fresh=(old,list)=>{
    const known=index(old)
    return list.filter(item=>!known.has(item.id))
  }
  const entering=before?.projectId!==after.projectId
  for(const p of fresh(before?.pending || [],after.pending)){
    events.push({approvalId:p.id,tone:'waiting',title:'Approval needed',
      project:`${p.projectName} (#${p.projectId})`,
      detail:p.projectName+' (#'+p.projectId+') · Request #'+p.id+' · '+(names[p.operation] || p.operation)+' · '+
        (p.args.currentTitle || p.args.title || p.args.name || p.args.text || 'Selection')})
  }
  if(entering){
    if(before && !events.length) add('Project opened',after.projects.find(p=>p.id===after.projectId)?.name)
    return events
  }
  for(const p of fresh(before.projects,after.projects)) add('Project created',p.name)
  const prior=index([...(before.archivedIdeas||[]),...(before.deletedIdeas||[])])
  for(const idea of fresh(before.ideas,after.ideas)) add(prior.has(idea.id)?'Idea restored':'Idea saved',idea.text,'idea')
  for(const idea of fresh(before.archivedIdeas||[],after.archivedIdeas||[])) add('Idea archived',idea.text,'idea')
  for(const idea of fresh(before.deletedIdeas||[],after.deletedIdeas||[])) add('Idea moved to Deleted',idea.text,'idea')
  const old=index(before.jobs)
  let selection=false
  for(const job of after.jobs){
    const prev=old.get(job.id)
    if(!prev){ add(before.archived?.some(j=>j.id===job.id)?'Job restored':'Job added',label(job),'good');continue }
    old.delete(job.id)
    if(prev.selected!==job.selected) selection=true
    if(prev.status!==job.status)
      add('Job moved to '+statusLabel(job.status),label(job),job.status==='blocked'?'danger':job.status==='done'?'good':'info')
    if(prev.title!==job.title || prev.plan!==job.plan) add('Job edited',label(job))
    if(prev.notes===job.notes) continue
    const notes=index(prev.notes)
    for(const n of job.notes){
      const was=notes.get(n.id)
      notes.delete(n.id)
      if(!was){
        const kind=n.kind[0].toUpperCase()+n.kind.slice(1)
        add(kind+(n.outcome?' · '+n.outcome:' added'),label(job),
          n.kind==='blocker'||n.outcome==='failed'?'danger':n.outcome==='successful'?'good':'info')
      } else if(was.resolvedAt!==n.resolvedAt)
        add(n.resolvedAt?'Blocker resolved':'Blocker reopened',label(job),n.resolvedAt?'good':'danger')
      else if(was.outcome!==n.outcome)
        add('Workaround · '+(n.outcome || 'outcome cleared'),label(job),n.outcome==='failed'?'danger':n.outcome==='successful'?'good':'waiting')
    }
    if(notes.size) add('Notes updated',label(job))
  }
  for(const job of old.values()) add(after.archived?.some(j=>j.id===job.id)?'Job archived':'Job removed',label(job),'waiting')
  if(selection) add('Selection saved',after.jobs.filter(j=>j.selected).length+' selected','quiet')
  if(!events.length && fresh(after.pending,before.pending).length)
    add('Request closed','The pending list changed','quiet')
  return events
}

// A new sound needs a full quiet period. Continuous traffic never ticks like a timer.
export function quietGate(gap=500) {
  let last=-Infinity
  return now=>{
    const play=now-last>=gap
    last=now
    return play
  }
}

// A soft low D, with a quiet octave for small speakers.
export function softTone(rate) {
  const data=new Float32Array(Math.floor(rate*.48))
  for(let i=0;i<data.length;i++){
    const t=i/rate, phase=2*Math.PI*146.83*t
    const attack=Math.sin(Math.PI/2*Math.min(1,t/.036))**2
    const fade=Math.cos(Math.PI/2*i/(data.length-1))**2
    data[i]=.022*attack*fade*Math.exp(-3*t)*(Math.sin(phase)+.22*Math.sin(2*phase))
  }
  return data
}

// Two short, softly struck rising notes, with a fade at both ends.
export function approvalChime(rate) {
  const samples=new Float32Array(Math.floor(rate*.46))
  for(const [start,hz] of [[0,523.25],[.18,784]]){
    for(let i=0;i<samples.length;i++){
      const t=i/rate-start
      if(t<0 || t>=.28)continue
      const envelope=Math.min(1,t/.013)*Math.exp(-13*t)*Math.min(1,(.28-t)/.04)
      const phase=2*Math.PI*hz*t
      samples[i]+=.022*envelope*(Math.sin(phase)+.1*Math.sin(2*phase))
    }
  }
  return samples
}
