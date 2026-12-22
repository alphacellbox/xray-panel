import { createHash, randomUUID } from 'node:crypto'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { link, mkdir, readFile, writeFile, rename, rm, stat } from 'node:fs/promises'
import { setTimeout as delay } from 'node:timers/promises'

const digest = s => createHash('sha256').update(s).digest('hex').slice(0,16)
const stateDir = join(homedir(),'.xray-panel','sessions')
export function classify(name) {
  const tool = name.toLowerCase()
  if (/^(?:mcp__xray[-_]panel__|xray_panel_)(?:list_gaps|add_gap|decide_gap|import_gap|set_job_progress|get_job_activity|report_job_activity)$/.test(tool)) return 'panel'
  if (/^(?:mcp__xray[-_]panel__|xray_panel_)(?:get_events|list_projects|list_jobs|list_ideas|get_request|get_governance|check_execution|add_idea|create_job|edit_job|update_job_status|add_job_note|add_blocker|add_workaround|update_workaround|resolve_blocker|delete_job|create_project)$/.test(tool)) return 'panel'
  if (/^(read|glob|grep|list|read_file|question)$/.test(tool)) return 'read'
  if (/^(edit|write|multiedit|patch|apply_patch|notebookedit)$/.test(tool)) return 'edit'
  if (/^(bash|shell|powershell|exec_command|shell_command)$/.test(tool)) return 'command'
  if (/^(agent|subagent|task|spawn_agent|send_message|followup_task)$/.test(tool)) return 'delegate'
  return 'other'
}
class ExpiredConnection extends Error {}
class PanelUnreachable extends Error {
  constructor(){super('X-Ray: cannot reach the panel server. Start X-Ray or check the connection, then retry.')}
}
class InvalidScope extends Error {
  constructor(){super('X-Ray: invalid project or job. Check both projectId and jobId.')}
}
async function send(method,params,connection) {
  const res=await fetch('http://127.0.0.1:8090/mcp',{method:'POST',redirect:'error',
    headers:{'Content-Type':'application/json','Accept':'application/json, text/event-stream',
      ...(connection?{'Mcp-Session-Id':connection}:{})},
    signal:AbortSignal.timeout(1800),
    body:JSON.stringify({jsonrpc:'2.0',id:1,method,params})}).catch(()=>{throw new PanelUnreachable()})
  if(res.status===404 && connection)throw new ExpiredConnection('MCP session expired')
  if(!res.ok) throw Error('Panel unavailable')
  const {result}=await res.json()
  if(result?.isError && result.content?.[0]?.text==='Error: Unknown project. Use list_projects.')throw new InvalidScope()
  if(!result || result.isError) throw Error('Panel refused check')
  if(method==='initialize') {
    const token=res.headers.get('Mcp-Session-Id')
    if(!token)throw Error('Missing MCP connection')
    return token
  }
  return JSON.parse(result.content[0].text)
}
const call=(name,args)=>send('tools/call',{name,arguments:args})
// Each chat gets its own server-issued connection. Nothing on disk, in a report, or
// in the model's context can be used to impersonate the connection after a restart.
const connections=new Map()
function scopedWrite(rpc,harness,id) {
  if(rpc!==call)return rpc
  if(!id)throw Error('Missing X-Ray session ID')
  const key=harness+':'+digest(String(id))
  return async function write(name,args,reconnect=true){
    let pending=connections.get(key)
    if(!pending){
      if(connections.size>=128)connections.delete(connections.keys().next().value)
      pending=send('initialize',{protocolVersion:'2025-03-26',capabilities:{},clientInfo:{name:'X-Ray '+harness,version:'1'}})
      connections.set(key,pending)
    }
    try{return await send('tools/call',{name,arguments:args},await pending)}
    catch(error){
      if(connections.get(key)===pending)connections.delete(key)
      // HTTP 404 means no dispatch occurred. Never replay an ambiguous start or approval.
      if(reconnect && error instanceof ExpiredConnection)return write(name,args,false)
      throw error
    }
  }
}

// Check-ins are best effort. An activity response can never be an execution decision.
async function checkIn(rpc,harness,id,check,action) {
  const {projectId,jobId,activity:a}=check
  if(!check.allowed || a?.automatic!==true || !Number.isSafeInteger(a.revision) || a.revision<0)return
  const write=scopedWrite(rpc,harness,id)
  let revision=a.revision
  const publish=async kind=>{
    const r=await write('report_job_activity',{projectId,id:jobId,revision,kind,action,eventId:randomUUID(),reportedAt:new Date().toISOString()})
    if(r.status!=='approved'||r.projectId!==projectId||r.jobId!==jobId||!Number.isSafeInteger(r.activityRevision)||r.activityRevision<=revision)
      throw Error('Unconfirmed check-in')
    revision=r.activityRevision
  }
  // Keep explicit summaries visible. Repeat category hints at most every two minutes.
  const age=Date.now()-Date.parse(a.updatedAt)
  if(!revision || ['start','resume','toolFailure'].includes(a.kind) || age>=(a.kind==='tool'?120_000:600_000))await publish('tool')
  return ()=>publish('toolFailure').catch(()=>{})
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
// Verify the exact job and approved operation, not just the event.
async function continuation(events,projectId,rpc) {
  const candidates=events.filter(({jobId,payload:p})=>Number.isSafeInteger(jobId) &&
    p.type==='decision' && p.decision==='approved' && Number.isSafeInteger(p.requestId) &&
    ['create_job','update_job_status'].includes(p.operation) && (!p.to || p.to==='inprogress'))
  if(!candidates.length)return ''
  const {jobId,payload}=candidates.at(-1)
  const auth=await rpc('check_execution',{jobId,projectId,action:'other'})
  if(auth.allowed!==true || auth.projectId!==projectId || auth.jobId!==jobId)return ''
  const [request,jobs]=await Promise.all([
    rpc('get_request',{id:payload.requestId}),rpc('list_jobs',{projectId})
  ])
  if(request.state!=='approved' || request.id!==payload.requestId || request.projectId!==projectId ||
     request.jobId!==jobId || request.operation!==payload.operation ||
     !jobs.some(j=>j.id===jobId && j.projectId===projectId && j.status==='inprogress' && j.archived===false))return ''
  return `Check whether request #${request.id} for job #${jobId} is the exact outstanding execution proposal from this chat. Re-read get_request, project, job plan, status and check_execution for project #${projectId} and job #${jobId}. If the user's original request still applies, scope matches and authorization is current, continue that work now without another prompt. Otherwise acknowledge only. Never override a user stop.`
}

const reportFields={
  kind:{type:'string',enum:['step','milestone','failure']},revision:{type:'integer',minimum:0},
  eventId:{type:'string',description:'New lowercase UUID. Reuse the same report for a retry.'},
  step:{type:'string',maxLength:180},next:{type:'string',maxLength:180},completed:{type:'string',maxLength:180},
  evidence:{type:'string',maxLength:300},reportedAt:{type:'string',description:'Original ISO timestamp, if delayed.'}
}
// A native tool, separate from execute. No caller-supplied RPC names, credentials or session IDs.
export function followUpTool({rpc=call,dir=stateDir}={}) {
  return {
    name:'xray_followup',
    description:'Check to list projects. Select the user’s explicit projectId for this chat. Propose or start only requested jobs. Verify approval; never resubmit pending requests. Report public steps for the approved projectId and jobId with the revision from get_job_activity. Milestones require completed and evidence. Omit secrets, prompts, tool data and internal reasoning.',
    options:{codemode:false},
    input:{type:'object',additionalProperties:false,required:['action'],properties:{
      action:{type:'string',enum:['check','select','propose','start','report']},projectId:{type:'integer',minimum:1},jobId:{type:'integer',minimum:1},title:{type:'string'},plan:{type:'string'},
      report:{type:'object',additionalProperties:false,required:['kind','revision','eventId','step','next'],properties:reportFields},
      requestId:{type:'integer',minimum:1}
    }},
    async execute(input,ctx) {
      if(ctx.automation)throw Error('Interactive use only')
      const {projectId}=input
      if(input.action==='select') {
        const chosen=await chooseProject('opencode',ctx.sessionID,projectId,{dir,rpc})
        return {content:JSON.stringify({projectId:chosen})}
      }
      if(input.action==='report') {
        // OpenCode can share its primary MCP connection between chats. Send reports
        // on the same private connection as this chat's automatic category updates.
        const {jobId,report}=input
        if(!Number.isSafeInteger(projectId) || !Number.isSafeInteger(jobId) || !report ||
            !reportFields.kind.enum.includes(report.kind) || Object.keys(report).some(k=>!Object.hasOwn(reportFields,k)))
          throw Error('Expected a scoped public step, milestone or failure')
        const selected=await load(choicePath(dir,'opencode',ctx.sessionID))
        if(selected.projectId!==projectId)throw Error('Confirm the project for this chat before reporting')
        const check=await rpc('check_execution',{projectId,jobId,action:'other'})
        if(check.allowed!==true || check.projectId!==projectId || check.jobId!==jobId)throw Error('Job is not approved for this project')
        const result=await scopedWrite(rpc,'opencode',ctx.sessionID)('report_job_activity',{...report,projectId,id:jobId})
        return {content:JSON.stringify(result)}
      }
      const projects=await rpc('list_projects',{})
      if(input.action==='check' && projectId===undefined)return {content:JSON.stringify(projects)}
      if(!Number.isSafeInteger(projectId)||!projects.some(p=>p.id===projectId))throw Error('Specify projectId')
      const jobs=await rpc('list_jobs',{projectId})
      if(input.action==='check') {
        const result={projectId,jobs:jobs.map(({id,title,status})=>({id,title,status}))}
        if(input.requestId!==undefined) {
          const req=await rpc('get_request',{id:input.requestId})
          if(req.projectId!==projectId)throw Error('Request outside project')
          result.request=req
        }
        return {content:JSON.stringify(result)}
      }
      if(input.action==='start'){
        if(!jobs.some(j=>j.id===input.jobId && j.projectId===projectId && j.status==='planned' && j.archived===false))
          throw Error('Expected a planned job in this project')
        return {content:JSON.stringify(await scopedWrite(rpc,'opencode',ctx.sessionID)('update_job_status',{projectId,id:input.jobId,status:'inprogress'}))}
      }
      if(input.action!=='propose'||!input.title?.trim()||!input.plan?.trim())throw Error('Expected title and plan')
      const proposal=await scopedWrite(rpc,'opencode',ctx.sessionID)('create_job',{projectId,status:'inprogress',title:input.title,plan:input.plan})
      return {content:JSON.stringify(proposal)}
    }
  }
}

async function load(file) {
  try{return JSON.parse(await readFile(file,'utf8'))}
  catch(e){if(e.code==='ENOENT') return {}; throw e}
}
async function save(file,state,onlyIfAbsent=false) {
  const tmp=file+'.'+randomUUID()+'.tmp'
  try {
    await writeFile(tmp,JSON.stringify(state),{mode:0o600})
    if(onlyIfAbsent){
      // Publish complete JSON without replacing a simultaneous explicit choice.
      try {await link(tmp,file)} catch(error){if(error.code!=='EEXIST')throw error}
      await rm(tmp,{force:true})
      return
    }
    // Windows may briefly lock a just-read choice or cursor. Keep the old
    // file intact until the replacement succeeds; never delete it to retry.
    for(let retry=0;;retry++){
      try {return await rename(tmp,file)}
      catch(error) {
        if(process.platform!=='win32' || retry>=3 || !['EPERM','EBUSY','EACCES'].includes(error.code))throw error
        await delay(15*2**retry)
      }
    }
  } catch(error) {
    await rm(tmp,{force:true}).catch(()=>{})
    throw error
  }
}
// Keep the preference separate: an in-flight cursor update must never undo a switch.
function choicePath(dir,harness,id) {
  if(!id || !['codex','opencode','claude'].includes(harness))throw Error('Missing X-Ray session ID')
  return join(dir,harness+'-'+digest(String(id))+'.project.json')
}
export async function chooseProject(harness,id,target,{dir=stateDir,rpc=call}={}) {
  const file=choicePath(dir,harness,id)
  let matches,unreachable=false
  try {
    const projects=target===null?[]:await rpc('list_projects',{})
    matches=projects.filter(p=>typeof target==='string'
      ? p.name?.toLowerCase()===target.trim().toLowerCase() : p.id===target)
  } catch(error) {
    if(harness==='opencode')throw error
    unreachable=error instanceof PanelUnreachable
  }
  await mkdir(dir,{recursive:true,mode:0o700})
  const projectId=matches?.length===1?matches[0].id:null
  // A later PreToolUse runs separately. Persist only a code or numeric ID,
  // never a prompt, name or server error. A failed switch clears the old choice.
  const choice={projectId}
  if(projectId===null && harness!=='opencode'){
    if(!matches)choice.rejected=unreachable?'unreachable':'unavailable'
    else if(target===null)choice.rejected='invalid'
    else if(matches.length)choice.rejected='ambiguous'
    else choice.rejected=Number.isSafeInteger(target)?target:'name'
  }
  await save(file,choice)
  return projectId
}
function rejectionReason(rejected){
  if(Number.isSafeInteger(rejected))return `Project #${rejected} not found. `
  if(rejected==='name')return 'Project name not found. Check the name or use its ID. '
  if(rejected==='ambiguous')return 'Ambiguous project name. Use its numeric ID. '
  if(rejected==='invalid')return 'Invalid or ambiguous selection. Specify one project. '
  if(rejected==='unreachable')return 'Cannot reach the panel server. Start X-Ray and repeat the project selection. '
  if(rejected==='unavailable')return 'Could not verify the project. Retry selection when the panel is available. '
  return ''
}
async function sessionChoice(dir,harness,id,launchParent,rpc){
  const file=choicePath(dir,harness,id)
  const current=await load(file)
  if(harness!=='claude' || !launchParent || Object.hasOwn(current,'projectId') || current.rejected)return current
  const parent=await launchParent()
  if(!parent)return current
  const {projectId,rejected}=await load(choicePath(dir,'claude',parent))
  if(rejected || !Number.isSafeInteger(projectId) || projectId<1)return current
  // Copy only an existing project. Check the child's own job and policy below.
  const projects=await rpc('list_projects',{})
  if(projects.some(p=>p.id===projectId))await save(file,{projectId},true)
  return load(file)
}
export async function inspect(harness,id,tool,{dir=stateDir,rpc=call,projectId:project,jobId,track=false,launchParent}={}) {
  const action=tool?classify(tool):'context'
  if(action==='panel') return {allowed:true,context:''}
  if(!id || !['codex','opencode','claude'].includes(harness)) return {allowed:false,context:'Missing X-Ray session ID'}
  const session=harness+'-'+digest(String(id))
  const file=join(dir,session+'.json')
  const lock=file+'.lock'
  let state={},locked=false
  try {
    await mkdir(dir,{recursive:true,mode:0o700})
    const {projectId:choice,rejected}=await sessionChoice(dir,harness,id,launchParent,rpc)
    if(choice && project!==undefined && project!==choice)
      return {allowed:false,context:`X-Ray project #${choice} selected. Confirm a project switch with the user first.`}
    let check
    if(!rejected && (project!==undefined || jobId!==undefined)) {
      if(!Number.isSafeInteger(project)||project<1||!Number.isSafeInteger(jobId)||jobId<1)throw new InvalidScope()
      check=await rpc('check_execution',{projectId:project,jobId,action:tool?action:'other'})
      if(check.projectId!==project||check.jobId!==jobId)throw new InvalidScope()
    } else {
      const projectId=choice
      if(!Number.isSafeInteger(projectId))return {
        allowed:action==='context'||tool==='question',
        context:'X-Ray: '+rejectionReason(rejected)+'ask which project to use before project work. Never use the dashboard as a default. '+
          (harness==='opencode'?'Use xray_followup check to list projects and select with the user’s chosen projectId.':'Use the prompt: Use X-Ray project #ID or Use X-Ray project "Name".')
      }
      const rules=await rpc('get_governance',{projectId})
      if(typeof rules.strict!=='boolean')throw Error('Missing rules')
      const restricted=action==='read'?!rules.read:action!=='context' && (rules[action]??true)
      check={projectId,managed:rules.strict,rules,allowed:!rules.strict||!restricted,
        reason:'Specify projectId and jobId for this action.'}
    }
    if(typeof check.allowed!=='boolean'||!Number.isSafeInteger(check.projectId)) throw Error('Invalid decision')
    const {projectId,allowed,managed,rules}=check
    const header=jobId?`X-Ray · project #${projectId} · job #${jobId}`:`X-Ray · session project #${projectId}. Use this explicit projectId until the user switches projects.`
    if(!allowed && harness!=='codex') return {allowed:false,context:header+' · '+check.reason}
    const failure=track && jobId && tool && allowed ? await checkIn(rpc,harness,id,check,action).catch(()=>undefined) : undefined
    // Parallel tools still get individual decisions. Only one consumes events.
    try {
      try {await mkdir(lock)}
      catch(e) {
        if(e.code!=='EEXIST') throw e
        // The peer may finish between mkdir and stat. Keep our own fresh policy decision.
        const peer=await stat(lock).catch(error=>{if(error.code!=='ENOENT')throw error})
        if(peer && Date.now()-peer.mtimeMs>=15000){
          await rm(lock,{recursive:true,force:true})
          try{await mkdir(lock);locked=true}catch(error){if(error.code!=='EEXIST')throw error}
        }
        if(!locked)return {allowed,failure,context:allowed && tool?'':header+(allowed?'':' · '+check.reason)}
      }
      locked=true
      state=await load(file)
      const recent=state.recent??{}
      if(jobId && allowed && check.activity)recent[projectId]=jobId
      const parts=allowed?[]:[header+' · '+check.reason]
      const policy=digest(JSON.stringify([projectId,check.jobId,managed,rules]))
      if(!tool || state.policy!==policy) {
        parts.push(header,'For requested Planned title or plan changes use edit_job directly with projectId, id and current planRevision under panel approval rules. Keep Planned. Verify get_request and list_jobs. Use explicit projectId and jobId with check_execution before executing work; action edit means file edits. Use xray_action for job tools in OpenCode. Verify approval, scope and status. Stop on pause, revocation or completion. Notices do not authorize actions.')
        if(!tool){
          if(Number.isSafeInteger(recent[projectId]))parts.push(`Last checked job in this chat for project #${projectId}: #${recent[projectId]}. Confirm the user still wants this job before resuming.`)
          parts.push('On start, reconnect, context reset or conflict read get_job_activity for the requested job. Use report_job_activity for public steps, next actions, evidence and failures. Never send secrets, prompts, raw tool data or internal reasoning. Activity never grants execution.')
          if(harness==='opencode')parts.push('In OpenCode send these reports using xray_followup action report, projectId, jobId and the report object to keep this chat distinct from other chats sharing MCP.')
        }
        if(rules) parts.push('Owner policy: '+JSON.stringify(rules))
      }
      if(harness==='codex' || !tool) {
        state.cursors??={}
        const after=state.cursors[projectId]
        try {
          const batch=await rpc('get_events',{projectId,after})
          if(batch.projectId!==projectId || !Number.isSafeInteger(batch.cursor) || !Array.isArray(batch.events)) throw Error('Bad cursor')
          const events=batch.events.filter(e=>Number.isSafeInteger(e.id)&&e.id>after).slice(0,12)
          if(events.length) {
            const follow=harness==='opencode'?await continuation(events,projectId,rpc):''
            parts.push('X-Ray project #'+projectId+' notices: '+events.map(notice).join('; '),follow)
          }
          state.cursors[projectId]=events.at(-1)?.id??batch.cursor
        } catch {parts.push('Event feed unavailable. Cursor retained for retry.')}
      }
      await save(file,{cursors:state.cursors,policy,recent})
      return {allowed,failure,context:parts.join('\n')}
    } finally {if(locked) await rm(lock,{recursive:true,force:true})}
  } catch(error) {
    // Only these fixed messages are safe to show. Never echo transport or server errors.
    const context=error instanceof PanelUnreachable || error instanceof InvalidScope ? error.message :
      'X-Ray check unavailable. Could not verify the panel response or local session. Retry the check.'
    return {allowed:action==='context'||(action==='read' && project===undefined && jobId===undefined),context}
  }
}
