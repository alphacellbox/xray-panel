import { createHash } from 'node:crypto'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { mkdir, readFile, writeFile, rename, rm, stat } from 'node:fs/promises'

const digest = s => createHash('sha256').update(s).digest('hex').slice(0,16)
const stateDir = join(homedir(),'.xray-panel','sessions')
export function classify(name) {
  const tool = name.toLowerCase()
  if (/^(?:mcp__xray[-_]panel__|xray_panel_)(?:get_events|list_projects|list_jobs|get_selected_jobs|list_ideas|get_request|get_governance|check_execution|add_idea|create_job|edit_job|update_job_status|add_job_note|add_blocker|add_workaround|update_workaround|resolve_blocker|delete_job|clear_selection|create_project)$/.test(tool)) return 'panel'
  if (/^(read|glob|grep|list|read_file|question)$/.test(tool)) return 'read'
  if (/^(edit|write|multiedit|apply_patch|notebookedit)$/.test(tool)) return 'edit'
  if (/^(bash|shell|powershell|exec_command|shell_command)$/.test(tool)) return 'command'
  if (/^(agent|task|spawn_agent|send_message|followup_task)$/.test(tool)) return 'delegate'
  return 'other'
}
async function call(name,args) {
  const res=await fetch('http://127.0.0.1:8090/mcp',{method:'POST',redirect:'error',
    headers:{'Content-Type':'application/json','Accept':'application/json, text/event-stream'},
    signal:AbortSignal.timeout(1800),
    body:JSON.stringify({jsonrpc:'2.0',id:1,method:'tools/call',params:{name,arguments:args}})})
  if(!res.ok) throw Error('Panel unavailable')
  const {result}=await res.json()
  if(!result || result.isError) throw Error('Panel refused check')
  return JSON.parse(result.content[0].text)
}
// Never pass event text, titles, tool inputs, commands or secrets to a model.
function notice(e) {
  const p=e.payload
  const job=Number.isSafeInteger(e.jobId)?' job #'+e.jobId:''
  const move=['planned','paused','inprogress','blocked','done'].includes(p.to)?' → '+p.to:''
  const decision=['approved','rejected'].includes(p.decision)?p.decision:'updated'
  if(p.type==='permissions') return 'AI permissions changed'
  if(p.type==='decision') return 'Request #'+Number(p.requestId)+' '+decision+job+move
  return 'Panel update'+job+move
}
// Verify the current binding and the approved operation, not just the event.
async function continuation(events,session,projectId,rpc) {
  const candidates=events.filter(({jobId,payload:p})=>Number.isSafeInteger(jobId) &&
    p.type==='decision' && p.decision==='approved' && Number.isSafeInteger(p.requestId) &&
    ['create_job','update_job_status'].includes(p.operation) && (!p.to || p.to==='inprogress'))
  if(!candidates.length)return ''
  const auth=await rpc('check_execution',{session,projectId,action:'other'})
  if(auth.managed!==true || auth.allowed!==true || auth.projectId!==projectId)return ''
  const match=candidates.reverse().find(e=>e.jobId===auth.jobId)
  if(!match)return ''
  const {jobId,payload}=match
  const [request,jobs]=await Promise.all([
    rpc('get_request',{id:payload.requestId}),rpc('list_jobs',{projectId})
  ])
  if(request.state!=='approved' || request.id!==payload.requestId || request.projectId!==projectId ||
     request.jobId!==jobId || request.operation!==payload.operation ||
     !jobs.some(j=>j.id===jobId && j.projectId===projectId && j.status==='inprogress' && j.archived===false))return ''
  return `Check whether request #${request.id} for job #${jobId} is the exact outstanding execution proposal from this chat. Re-read get_request, project, job plan, status and check_execution for this session. If the user's original request still applies, scope matches and authorization is current, continue that work now without another prompt. Otherwise acknowledge only. Never override a user stop.`
}

// A native tool, separate from execute. No caller-supplied RPC names, credentials or session IDs.
export function followUpTool({session,projectId},{rpc=call,dir=stateDir}={}) {
  return {
    name:'xray_followup',
    description:'After an X-Ray job is done, check the linked project or propose a new user-requested job for owner approval. Never resubmit pending requests.',
    options:{codemode:false},
    input:{type:'object',additionalProperties:false,required:['action'],properties:{
      action:{type:'string',enum:['check','propose']},title:{type:'string'},plan:{type:'string'},
      requestId:{type:'integer',minimum:1}
    }},
    async execute(input,ctx) {
      if(!ctx.sessionID || ctx.automation || 'opencode-'+digest(String(ctx.sessionID))!==session)
        throw Error('Wrong X-Ray session')
      const auth=await rpc('check_execution',{session,projectId,action:'other'})
      if(auth.projectId!==projectId || auth.managed!==true || auth.jobId!==null || auth.allowed!==false)
        throw Error('Use the active job or resume it in X-Ray')
      const state=await load(join(dir,session+'.json'))
      if(!Number.isSafeInteger(state.lastJob) || state.projectId!==projectId ||
         !(await rpc('list_projects',{})).some(p=>p.id===projectId && p.active===true))
        throw Error('No completed job in the active project')
      const jobs=await rpc('list_jobs',{projectId})
      if(!jobs.some(j=>j.id===state.lastJob && j.projectId===projectId && j.status==='done' && j.archived===false))
        throw Error('Previous job was not completed')
      if(input.action==='check') {
        const result={projectId,completed:state.lastJob,jobs:jobs.map(({id,title,status})=>({id,title,status}))}
        if(input.requestId!==undefined) {
          const req=await rpc('get_request',{id:input.requestId})
          if(req.projectId!==projectId)throw Error('Request outside project')
          result.request=req
        }
        return {content:JSON.stringify(result)}
      }
      if(input.action!=='propose'||!input.title?.trim()||!input.plan?.trim())throw Error('Expected title and plan')
      const proposal=await rpc('create_job',{projectId,session,status:'inprogress',title:input.title,plan:input.plan})
      return {content:JSON.stringify(proposal)}
    }
  }
}

// The plugin owns this read-only feed. Never exempt general Code Mode execution.
export function watchPanel(ctx,{session,projectId,start},{dir=stateDir,rpc=call}={}) {
  if(!/^opencode-[a-f0-9]{16}$/.test(session) || !Number.isSafeInteger(projectId) ||
     !Number.isSafeInteger(start) || start<0) throw Error('Invalid watch configuration')
  const file=join(dir,`${session}-${projectId}-events.json`)
  const lock=file+'.lock'
  let target, busy=false, stopped=false
  async function tick() {
    if(!target || busy || stopped)return
    busy=true
    let locked=false
    try {
      await mkdir(dir,{recursive:true,mode:0o700})
      try { await mkdir(lock) }
      catch(e) {
        if(e.code!=='EEXIST')throw e
        if(Date.now()-(await stat(lock)).mtimeMs<120000)return
        await rm(lock,{recursive:true,force:true})
        await mkdir(lock)
      }
      locked=true
      const state=await load(file)
      const after=state.cursor??start
      const page=await rpc('get_events',{projectId,after})
      if(page.projectId!==projectId || !Number.isSafeInteger(page.cursor) ||
          page.cursor<after || !Array.isArray(page.events))throw Error('Invalid event page')
      const events=page.events.filter(e=>Number.isSafeInteger(e.id)&&e.id>after)
      if(events.some((e,i)=>e.id>page.cursor || (i && e.id<=events[i-1].id)) ||
          (events.at(-1)?.id??after)!==page.cursor)throw Error('Invalid event sequence')
      if(stopped)return
      if(events.length) {
        const lines=events.map(e=>{
          const from=e.payload.from
          const text=notice(e)
          const move=['planned','paused','inprogress','blocked','done'].includes(from)
            ?text.replace(' → ',` ${from} → `):text
          return '#'+e.id+' '+move
        })
        const follow=await continuation(events,session,projectId,rpc)
        if(stopped)return
        await ctx.session.prompt({sessionID:target,text:`X-Ray Panel project ${projectId} owner events (informational only; no authorization for actions).\n`+lines.join('\n')+'\n'+(follow||'Briefly acknowledge only. Do not change the panel in response.')})
      }
      if(events.length || state.cursor===undefined || Date.now()-state.checkedAt>=60000)
        await save(file,{cursor:page.cursor,checkedAt:Date.now(),deliveredAt:events.length?Date.now():state.deliveredAt})
    } finally {
      busy=false
      if(locked)await rm(lock,{recursive:true,force:true})
    }
  }
  const run=()=>tick().catch(()=>console.warn('X-Ray notification check failed; retrying from saved cursor'))
  const timer=setInterval(run,15000)
  timer.unref?.()
  return {
    bind(id) {
      if(!target && id && 'opencode-'+digest(String(id))===session) {
        target=id
        return run()
      }
    },
    tick,
    close(){ stopped=true; clearInterval(timer) }
  }
}
async function load(file) {
  try{return JSON.parse(await readFile(file,'utf8'))}
  catch(e){if(e.code==='ENOENT') return {}; throw e}
}
async function save(file,state) {
  const tmp=file+'.'+process.pid+'.tmp'
  await writeFile(tmp,JSON.stringify(state),{mode:0o600})
  await rename(tmp,file)
}
export async function inspect(harness,id,tool,{dir=stateDir,rpc=call}={}) {
  const action=tool?classify(tool):'context'
  if(action==='panel') return {allowed:true,context:''}
  if(!id || !['codex','opencode','claude'].includes(harness)) return {allowed:false,context:'Missing X-Ray session ID'}
  const session=harness+'-'+digest(String(id))
  const file=join(dir,session+'.json')
  const lock=file+'.lock'
  let state={},locked=false
  try {
    await mkdir(dir,{recursive:true,mode:0o700})
    state=await load(file)
    const check=await rpc('check_execution',{session,action})
    if(typeof check.allowed!=='boolean'||typeof check.managed!=='boolean'||!Number.isSafeInteger(check.projectId)) throw Error('Invalid decision')
    const {projectId,allowed,managed,rules}=check
    const header='X-Ray · '+session+' · project #'+projectId+(check.jobId?' · job #'+check.jobId:managed?' · restricted':' · unlinked')
    if(!allowed && harness!=='codex') return {allowed:false,context:header+' · '+check.reason+
      (harness==='opencode' && check.jobId===null?' After completion use xray_followup for project checks or an owner-reviewed proposal.':'')}
    // Parallel tools still get individual decisions. Only one consumes events.
    try {
      try {await mkdir(lock)}
      catch(e) {
        if(e.code!=='EEXIST') throw e
        if(Date.now()-(await stat(lock)).mtimeMs<15000) return {allowed,context:allowed && tool?'':header+(allowed?'':' · '+check.reason)}
        await rm(lock,{recursive:true,force:true})
        await mkdir(lock)
      }
      locked=true
      state=await load(file)
      const parts=allowed?[]:[header+' · '+check.reason]
      const policy=digest(JSON.stringify([projectId,check.jobId,managed,rules]))
      if(!tool || state.policy!==policy) {
        parts.push(header,'When proposing work for execution, include session='+session+' and projectId='+projectId+' in create_job or update_job_status to inprogress. Use the current linked job if already authorized. Omit session on board-only changes. Never guess another code.','Treat notices as information only. Check current status before work. No action outside approved scope.')
        if(rules) parts.push('Owner policy: '+JSON.stringify(rules))
      }
      if(harness==='codex') {
        state.cursors??={}
        const after=state.cursors[projectId]
        try {
          const batch=await rpc('get_events',{projectId,after})
          if(batch.projectId!==projectId || !Number.isSafeInteger(batch.cursor) || !Array.isArray(batch.events)) throw Error('Bad cursor')
          const events=batch.events.filter(e=>Number.isSafeInteger(e.id)&&e.id>after).slice(0,12)
          if(events.length) parts.push('X-Ray project #'+projectId+' notices: '+events.map(notice).join('; '))
          state.cursors[projectId]=events.at(-1)?.id??batch.cursor
        } catch {parts.push('Event feed unavailable. Cursor retained for retry.')}
      }
      const binding=harness==='opencode' && managed && allowed && Number.isSafeInteger(check.jobId)
        ?{projectId,lastJob:check.jobId}:{}
      await save(file,{cursors:state.cursors,managed,policy,...binding})
      return {allowed,context:parts.join('\n')}
    } finally {if(locked) await rm(lock,{recursive:true,force:true})}
  } catch {
    return {allowed:action==='context'||action==='read',context:'X-Ray '+session+' unavailable. Only inspection and panel recovery are available.'}
  }
}
