export const names = {return_to_progress:'Returned to Inprogress · no open blockers',add_blocker:'Add blocker',add_workaround:'Add workaround',resolve_blocker:'Resolve blocker',
  update_workaround:'Update workaround',create_project:'Create project', move_job:'Move job', add_idea:'Add idea',create_job:'Create job', edit_job:'Edit job', update_job_status:'Change status',
  delete_job:'Delete job', clear_selection:'Clear selection', add_job_note:'Add note', undo:'Undo'}

const index = list => new Map(list.map(item=>[item.id,item]))
const label = job => '#'+job.id+' · '+job.title

// Compare confirmed snapshots only. Polls never imply new activity by themselves.
export function changes(before,after) {
  if (!before || !after || before===after) return []
  const events=[]
  function add(title,detail,tone='info'){events.push({title,detail,tone})}
  if(before.projectId!==after.projectId){
    add('Project opened',after.projects.find(p=>p.id===after.projectId)?.name)
    return events
  }
  const fresh=(old,list)=>{
    const known=index(old)
    return list.filter(item=>!known.has(item.id))
  }
  for(const p of fresh(before.pending,after.pending)){
    add('Approval needed', '#'+p.id+' · '+(names[p.operation] || p.operation)+' · '+
      (p.args.currentTitle || p.args.title || p.args.name || p.args.text || 'Selection'),'waiting')
  }
  for(const p of fresh(before.projects,after.projects)) add('Project created',p.name)
  for(const idea of fresh(before.ideas,after.ideas)) add('Idea saved',idea.text,'idea')
  const old=index(before.jobs)
  let selection=false
  for(const job of after.jobs){
    const prev=old.get(job.id)
    if(!prev){ add('Job added',label(job),'good');continue }
    old.delete(job.id)
    if(prev.selected!==job.selected) selection=true
    if(prev.status!==job.status)
      add('Job moved to '+job.status,label(job),job.status==='blocked'?'danger':job.status==='done'?'good':'info')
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
  for(const job of old.values()) add('Job removed',label(job),'waiting')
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

// A low, rolling wash with a filtered foam layer. No tones or remote samples.
export function surf(rate,random=Math.random) {
  const data=new Float32Array(Math.floor(rate*.48))
  let low=0,mid=0,high=0
  const smooth=hz=>1-Math.exp(-2*Math.PI*hz/rate)
  const a=smooth(90),b=smooth(560),c=smooth(1550)
  for(let i=0;i<data.length;i++){
    const t=i/(data.length-1), n=random()*2-1
    low+=a*(n-low)
    mid+=b*(n-mid)
    high+=c*(n-high)
    const swell=Math.sin(Math.PI*Math.pow(t,0.68))**2
    data[i]=Math.min(.045,Math.max(-.045,((mid-low)*.061+(high-mid)*.018*t)*swell))
  }
  return data
}
