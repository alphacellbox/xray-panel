import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp,rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { handle } from '../governance/hook.mjs'
import { connector } from '../governance/opencode.mjs'
import { classify,inspect,watchPanel,followUpTool } from '../governance/client.mjs'
import { createHash } from 'node:crypto'

async function fixture(t) {
  const dir=await mkdtemp(join(tmpdir(),'xray-cursor-'))
  t.after(()=>rm(dir,{recursive:true,force:true}))
  const data={projectId:1,events:[],allowed:true}
  async function rpc(name,args) {
    if(data.offline) throw Error('offline')
    if(name==='check_execution') return {allowed:data.allowed,reason:'Stopped',managed:true,projectId:data.projectId,rules:{strict:true}}
    assert.equal(name,'get_events')
    if(data.feedDown)throw Error('feed offline')
    const list=data.events.filter(e=>e.project===args.projectId)
    return {projectId:args.projectId,cursor:list.at(-1)?.id??0,events:list.filter(e=>e.id>args.after)}
  }
  const input={session_id:'fixture',hook_event_name:'UserPromptSubmit'}
  return {data,input,opts:{dir,rpc},run:(h='codex',extra={})=>handle(h,{...input,...extra},{dir,rpc})}
}
function event(id,project=1) {
  return {id,project,jobId:id,payload:{type:'status',to:'paused',text:'private job title'}}
}
test('Codex starts at head, recovers missed events, filters by project and omits private text',async t=>{
  const {data,run}=await fixture(t)
  data.events.push(event(1))
  assert.equal((await run()).systemMessage,undefined)
  data.events.push(event(2),event(3,2))
  data.feedDown=true
  assert.match((await run()).hookSpecificOutput.additionalContext,/retained/)
  data.feedDown=false
  const notice=(await run()).systemMessage
  assert.match(notice,/job #2 → paused/)
  assert.doesNotMatch(notice,/private|#3|job #1 /)
  assert.equal((await run()).systemMessage,undefined)
  data.projectId=2
  await run()
  data.events.push(event(4,2))
  assert.match((await run()).systemMessage,/job #4/)
  data.projectId=1
  assert.equal((await run()).systemMessage,undefined)
})
test('parallel hooks consume a notice once, paginate and isolate sessions',async t=>{
  const {data,run}=await fixture(t)
  await run()
  await run('codex',{session_id:'other'})
  for(let i=1;i<=14;i++)data.events.push(event(i))
  const results=await Promise.all([run(),run(),run()])
  const lines=results.concat(await run()).map(r=>r.systemMessage).join(' ')
  assert.equal(lines.match(/paused/g).length,14)
  assert.match((await run('codex',{session_id:'other'})).systemMessage,/job #1 /)
})
test('decision is checked on every tool and outage denies actions for both CLI hooks',async t=>{
  for(const harness of ['codex','claude']){
    const {data,run}=await fixture(t)
    const tool={hook_event_name:'PreToolUse',tool_name:'Bash',tool_input:{command:'private command'}}
    assert.doesNotMatch(JSON.stringify(await run(harness,tool)),/deny|private command/)
    data.allowed=false
    assert.equal((await run(harness,tool)).hookSpecificOutput.permissionDecision,'deny')
    data.offline=true
    assert.equal((await run(harness,tool)).hookSpecificOutput.permissionDecision,'deny')
    assert.deepEqual(await run(harness,{...tool,tool_name:'mcp__xray-panel__get_request'}),{})
  }
})
test('OpenCode refuses execution and preserves existing denials',async t=>{
  const {data,opts}=await fixture(t)
  const hooks={}
  const registry={hook:(name,fn)=>{hooks[name]=fn}}
  await connector((h,id,tool)=>inspect(h,id,tool,opts)).setup({tool:registry,permission:registry,session:registry})
  const e={sessionID:'a',tool:'edit',action:'edit',effect:'allow',system:[]}
  await hooks.context(e)
  assert.match(e.system[0].text,/opencode-/)
  await hooks['execute.before'](e)
  data.allowed=false
  await hooks.evaluate(e)
  assert.equal(e.effect,'deny')
  await assert.rejects(hooks['execute.before'](e),/Stopped/)
  data.allowed=true
  await hooks.evaluate(e)
  assert.equal(e.effect,'deny')
})
test('paused OpenCode receives scoped notices, retries rejected delivery and resumes once',async t=>{
  const {data,opts}=await fixture(t)
  const config={session:'opencode-'+createHash('sha256').update('desktop').digest('hex').slice(0,16),projectId:1,start:0}
  const delivered=[]
  let fail=false
  const ctx={session:{prompt:async msg=>{if(fail)throw Error('offline'); delivered.push(msg)}}}
  data.allowed=false
  for(const tool of ['execute','shell','patch','task','read'])
    assert.equal((await inspect('opencode','desktop',tool,opts)).allowed,false)
  const watch=watchPanel(ctx,config,opts)
  t.after(()=>watch.close())
  data.events.push(event(1),event(2,2))
  await watch.bind('other')
  assert.equal(delivered.length,0)
  await watch.bind('desktop')
  assert.match(delivered[0].text,/#1 .*paused/)
  assert.doesNotMatch(delivered[0].text,/private|job #2/)
  assert.equal(delivered[0].sessionID,'desktop')
  fail=true
  data.events.push({...event(3),payload:{type:'status',to:'inprogress'}})
  await assert.rejects(watch.tick(),/offline/)
  watch.close()
  fail=false
  const next=watchPanel(ctx,config,opts)
  t.after(()=>next.close())
  await next.bind('desktop')
  await next.tick()
  assert.equal(delivered.length,2)
  assert.match(delivered[1].text,/#3 .*inprogress/)
  assert.doesNotMatch(delivered[1].text,/#1 /)
})
test('only verified approvals for a currently authorized job prompt a scope recheck',async t=>{
  const {opts}=await fixture(t)
  const config={session:'opencode-'+createHash('sha256').update('chat').digest('hex').slice(0,16),projectId:1,start:0}
  const prompts=[]
  let jobId=31,allowed=true,status='inprogress',state='approved',id=0
  const rpc=async name=>{
    if(name==='get_events')return {projectId:1,cursor:++id,events:[{id,jobId:31,payload:{
      type:'decision',operation:'create_job',requestId:111,decision:'approved'}}]}
    if(name==='check_execution')return {allowed,managed:true,jobId,projectId:1}
    if(name==='get_request')return {id:111,jobId:31,projectId:1,state,operation:'create_job'}
    if(name==='list_jobs')return [{id:31,projectId:1,status,archived:false}]
    assert.fail(name)
  }
  const watch=watchPanel({session:{prompt:async m=>prompts.push(m.text)}},config,{...opts,rpc})
  t.after(()=>watch.close())
  await watch.bind('chat')
  assert.match(prompts[0],/continue that work now/)
  jobId=32
  await watch.tick()
  jobId=31
  allowed=false
  await watch.tick()
  allowed=true
  status='paused'
  await watch.tick()
  status='inprogress'
  state='rejected'
  await watch.tick()
  assert.equal(prompts.length,5)
  for(const text of prompts.slice(1))assert.match(text,/acknowledge only/)
})

test('completion allows only scoped follow-up checks and session-bound proposals',async t=>{
  const {opts}=await fixture(t)
  const session='opencode-'+createHash('sha256').update('chat').digest('hex').slice(0,16)
  const ctx={sessionID:'chat'}
  const auth={managed:true,allowed:true,projectId:1,jobId:31}
  const job={id:31,projectId:1,status:'inprogress',archived:false}
  const writes=[]
  opts.rpc=async (name,args)=>{
    if(name==='check_execution')return auth
    if(name==='list_projects')return [{id:1,active:true}]
    if(name==='list_jobs')return [job]
    if(name==='create_job'){writes.push(args);return {status:'pending',requestId:1}}
    assert.fail(name)
  }
  const tool=followUpTool({session,projectId:1},opts)
  await inspect('opencode','chat','shell',opts)
  auth.allowed=false
  const proposal={action:'propose',title:'Next',plan:'Requested'}
  await assert.rejects(tool.execute(proposal,ctx),/active job/)
  auth.jobId=null
  await assert.rejects(tool.execute(proposal,ctx),/not completed/)
  job.status='done'
  await assert.rejects(tool.execute(proposal,{sessionID:'other'}),/Wrong/)
  await assert.rejects(tool.execute({action:'delete_job'},ctx),/Expected/)
  assert.equal(writes.length,0)
  assert.equal(JSON.parse((await tool.execute({action:'check'},ctx)).content).completed,31)
  await tool.execute({...proposal,projectId:2,session:'wrong'},ctx)
  assert.deepEqual(writes,[{title:'Next',plan:'Requested',session,projectId:1,status:'inprogress'}])
  for(const name of ['execute','patch','shell','task'])
    assert.equal((await inspect('opencode','chat',name,opts)).allowed,false)
})
test('classifications are conservative and X-Ray has an exact allowlist',()=>{
  assert.equal(classify('Agent'),'delegate')
  assert.equal(classify('apply_patch'),'edit')
  assert.equal(classify('mcp__xray_panel__list_jobs'),'panel')
  assert.equal(classify('mcp__xray_panel__list_jobs_extra'),'other')
  assert.equal(classify('Bash'),'command')
  assert.equal(classify('Read'),'read')
})
