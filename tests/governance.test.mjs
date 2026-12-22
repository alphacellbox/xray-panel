import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdir,mkdtemp,readFile,readdir,rm,writeFile } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { handle } from '../governance/hook.mjs'
import { connector, jobAction } from '../governance/opencode.mjs'
import { chooseProject,classify,inspect,followUpTool } from '../governance/client.mjs'

async function fixture(t) {
  const dir=await mkdtemp(join(tmpdir(),'xray-cursor-'))
  t.after(()=>rm(dir,{recursive:true,force:true}))
  const data={projectId:1,events:[],allowed:true}
  async function rpc(name,args) {
    if(data.offline) throw Error('offline')
    if(name==='list_projects')return data.projects??[1,2].map(id=>({id,name:id===1?'Alpha':'Beta',viewing:data.projectId===id}))
    if(name==='get_governance')return {strict:!data.allowed,read:data.allowed}
    if(name==='check_execution') return {allowed:data.allowed,reason:'Stopped',managed:true,projectId:args.projectId,jobId:args.jobId,rules:{strict:true},activity:data.activity}
    if(name==='report_job_activity') {
      data.sent.push(args)
      if(data.lost)throw Error('Check-in declined')
      return {status:'approved',projectId:args.projectId,jobId:args.id,activityRevision:args.revision+1}
    }
    assert.equal(name,'get_events')
    if(data.feedDown)throw Error('feed offline')
    const list=data.events.filter(e=>e.project===args.projectId)
    return {projectId:args.projectId,cursor:list.at(-1)?.id??0,events:list.filter(e=>e.id>args.after)}
  }
  const input={session_id:'fixture',hook_event_name:'UserPromptSubmit'}
  for(const h of ['codex','claude'])await chooseProject(h,'fixture',1,{dir,rpc})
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
  await run('codex',{prompt:'Use X-Ray project "Beta" for this session.'})
  data.events.push(event(4,2))
  assert.match((await run()).systemMessage,/job #4/)
  data.projectId=1
  assert.equal((await run()).systemMessage,undefined)
})
test('parallel hooks consume a notice once, paginate and isolate sessions',async t=>{
  const {data,run,opts}=await fixture(t)
  await chooseProject('codex','other',1,opts)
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
  await chooseProject('opencode','a',1,opts)
  const registry={hook:(name,fn)=>{hooks[name]=fn}}
  await connector((h,id,tool)=>inspect(h,id,tool,opts)).setup({tool:registry,permission:registry,session:registry})
  const e={sessionID:'a',tool:'execute',action:'execute',effect:'allow',system:[]}
  await hooks.context(e)
  assert.doesNotMatch(e.system[0].text,/opencode-|session=/)
  await hooks['execute.before'](e)
  data.allowed=false
  await hooks.evaluate(e)
  assert.equal(e.effect,'deny')
  await assert.rejects(hooks['execute.before'](e),/projectId/)
  await assert.rejects(hooks['execute.before']({...e,tool:'edit'}),/xray_action/)
  data.allowed=true
  await hooks.evaluate(e)
  assert.equal(e.effect,'deny')
})
test('paused OpenCode receives scoped notices, retries rejected delivery and resumes once',async t=>{
  const {data,opts}=await fixture(t)
  const context=async()=> (await inspect('opencode','desktop',null,opts)).context
  await chooseProject('opencode','desktop',1,opts)
  await context()
  data.allowed=false
  for(const tool of ['execute','shell','patch','task','read'])
    assert.equal((await inspect('opencode','desktop',tool,opts)).allowed,false)
  data.events.push(event(1),event(2,2))
  const first=await context()
  assert.match(first,/job #1 .*paused/)
  assert.doesNotMatch(first,/private|job #2/)
  data.feedDown=true
  data.events.push({...event(3),payload:{type:'status',to:'inprogress'}})
  assert.match(await context(),/retained/)
  data.feedDown=false
  assert.match(await context(),/job #3 .*inprogress/)
  assert.doesNotMatch(await context(),/notices:/)
  data.projectId=2
  assert.match(await context(),/session project #1/)
  await chooseProject('opencode','desktop',2,opts)
  await context()
  data.events.push(event(4,2))
  assert.match(await context(),/job #4 .*paused/)
})
test('only verified approvals for a currently authorized job prompt a scope recheck',async t=>{
  const {opts}=await fixture(t)
  let jobId=31,allowed=true,status='inprogress',state='approved',id=0
  const rpc=async name=>{
    if(name==='get_events')return {projectId:1,cursor:++id,events:[{id,jobId:31,payload:{
      type:'decision',operation:'create_job',requestId:111,decision:'approved'}}]}
    if(name==='check_execution')return {allowed,managed:true,jobId,projectId:1}
    if(name==='get_request')return {id:111,jobId:31,projectId:1,state,operation:'create_job'}
    if(name==='list_jobs')return [{id:31,projectId:1,status,archived:false}]
    return opts.rpc(name,{})
  }
  const tick=async()=> (await inspect('opencode','chat',null,{...opts,rpc})).context
  await chooseProject('opencode','chat',1,opts)
  await tick()
  assert.match(await tick(),/continue that work now/)
  jobId=32
  assert.doesNotMatch(await tick(),/continue that work now/)
  jobId=31
  allowed=false
  assert.doesNotMatch(await tick(),/continue that work now/)
  allowed=true
  status='paused'
  assert.doesNotMatch(await tick(),/continue that work now/)
  status='inprogress'
  state='rejected'
  assert.doesNotMatch(await tick(),/continue that work now/)
})

test('concurrent choices survive dashboard changes and resume, independent of harness and job',async t=>{
  const {opts,data,run}=await fixture(t)
  const context=async id=>(await inspect('opencode',id,null,opts)).context
  const select=(sessionID,projectId)=>followUpTool(opts).execute({action:'select',projectId},{sessionID})
  assert.match(await context('new'),/ask which project/)
  await Promise.all([select('a',1),select('b',2),select('c',1)])
  data.projectId=2
  for(const id of ['a','b','c'])assert.match(await context(id),id==='b'?/project #2/:/project #1/)
  assert.equal((await inspect('opencode','a','shell',{...opts,projectId:2,jobId:3})).allowed,false)
  await select('a',2)
  assert.match(await context('a'),/project #2/)
  assert.match(await context('c'),/project #1/)
  await run('claude',{session_id:'a',prompt:'Use X-Ray project #1'})
  assert.match((await run('claude',{session_id:'a'})).hookSpecificOutput.additionalContext,/project #1/)
  assert.match(await context('a'),/project #2/)
  assert.match((await run('claude',{session_id:'a',prompt:'Use X-Ray project Unknown'})).hookSpecificOutput.additionalContext,/ask which project/)
})
async function desktop(t,harness){
  const {opts,data}=await fixture(t)
  data.projects=[{id:1,name:'Alpha',viewing:true},{id:5,name:'Other'},{id:8,name:'Wiki'}]
  const send=async(input,session_id='desktop',scope={})=>(await handle(harness,{session_id,...input},
    {...opts,projectId:undefined,jobId:undefined,...scope})).hookSpecificOutput
  return {data,dir:opts.dir,
    prompt:async(text,id)=>(await send({hook_event_name:'UserPromptSubmit',prompt:text},id))?.additionalContext,
    tool:(name,id,scope)=>send({hook_event_name:'PreToolUse',tool_name:name},id,scope)}
}
for(const app of ['claude','codex']){
  test(`${app}: selection with task works on the same and next turn without granting extra permissions`,async t=>{
    const {prompt,tool,data,dir}=await desktop(t,app)
    const names=['Read','ToolSearch','mcp__ccd_turn__update_plan','Agent']
    for(const name of names)assert.equal((await tool(name)).permissionDecision,'deny')
    assert.equal(await tool('mcp__xray_panel__list_projects'),undefined)
    const request='Use X-Ray project #8. Do the research and tell me your opinion.'
    assert.match(await prompt(request),/session project #8\b/)
    for(const name of names)assert.notEqual((await tool(name))?.permissionDecision,'deny')
    assert.match(await prompt('Continue.'),/session project #8\b/)
    assert.notEqual((await tool('Read'))?.permissionDecision,'deny')
    assert.equal((await tool('Read','new-chat')).permissionDecision,'deny')
    assert.equal((await tool('Read',undefined,{projectId:1,jobId:4})).permissionDecision,'deny')
    data.allowed=false
    assert.equal((await tool('Read')).permissionDecision,'deny')
    assert.equal((await tool('Bash',undefined,{projectId:8,jobId:4})).permissionDecision,'deny')
    for(const file of await readdir(dir))assert.doesNotMatch(await readFile(join(dir,file),'utf8'),/research|opinion/)
  })
  test(`${app}: explicit short IDs, standalone commands, quoted names, switches and multiline tasks`,async t=>{
    const {prompt,tool}=await desktop(t,app)
    for(const [text,id] of [
      ['use project 8 ,and then do your reserach and tell me your oponion',8],
      ['Use project #5, list this folder.',5],['Use X-Ray project #8',8],
      ['Switch to X-Ray project #5 and list the current folder.',5],
      ['Use X-Ray project "wiki". Check job #5.',8],['Use Xray project Alpha for this session!',1],
      ['Use project 8\r\nCheck the notes.\n> A quoted earlier reply.',8],
      ['Use X-Ray project #5 for this session.\nCheck job #72.',5],
      ['Use X-Ray project "Wiki" for this session',8],['Use X-Ray project\n#5!',5],
      ['Use project 8. Use project files to check job #72.',8],['Use project #5; check why.',5],
      ['Use project 8, then review the notes about project #5.',8],
      ['Use project 8 ,and then review.\n> Use X-Ray project #5',8],
      ['Use X-Ray project #8.\n1. Read the notes.\n2. Summarize.',8],
      ['Use project 8\r\n## Review\r\nRead the notes.',8]
    ]){
      assert.match(await prompt(text),new RegExp(`session project #${id}\\b`),text)
      assert.notEqual((await tool('Read'))?.permissionDecision,'deny')
    }
  })
  test(`${app}: unknown projects explain the denial, clear stale choices and allow recovery`,async t=>{
    const {prompt,tool,data}=await desktop(t,app)
    await prompt('Use X-Ray project #8')
    assert.match(await prompt('Use X-Ray project #999. Check something.'),/project #999 not found/i)
    assert.match((await tool('Read')).permissionDecisionReason,/project #999 not found/i)
    assert.match(await prompt('Continue'),/project #999 not found/i)
    assert.match(await prompt('Use X-Ray project "Missing". Do a task.'),/name.*not found/i)
    data.projects.push({id:9,name:'ALPHA'})
    assert.match(await prompt('Use X-Ray project "Alpha"'),/ambiguous|multiple/i)
    assert.equal((await tool('ToolSearch')).permissionDecision,'deny')
    assert.match(await prompt('Use project 8'),/session project #8\b/)
    assert.notEqual((await tool('Read'))?.permissionDecision,'deny')
    data.offline=true
    assert.match(await prompt('Use project 5, check my notes.'),/could not verify/i)
    data.offline=false
    assert.equal((await tool('Read')).permissionDecision,'deny')
    assert.equal((await tool('Read',undefined,{projectId:8,jobId:4})).permissionDecision,'deny')
    assert.match(await prompt('Use project 5'),/session project #5\b/)
  })
  test(`${app}: mentions and quotes never select; malformed and conflicting requests stay blocked`,async t=>{
    const {prompt,tool}=await desktop(t,app)
    for(const text of ['He said use project 8.','> Use X-Ray project #8','"Use project 8"','Please review:\nUse X-Ray project #8','Use project files as input.']){
      assert.match(await prompt(text),/ask which project/)
      assert.equal((await tool('Read')).permissionDecision,'deny')
    }
    for(const text of ['Use project 8 or 5','Use X-Ray project #8, #5','Use project #8.5','Use project 8abc',
      'Use X-Ray project #8. Switch to X-Ray project #5.', 'use project 8 and use project 5',
      'Use project 8,9','Use X-Ray project #0','Use X-Ray project #9007199254740993',
      'Use X-Ray project','Use X-Ray project #','Use X-Ray project "Wiki','Use project -8',
      'Use project 8, and then use project #5','Use X-Ray project "Alpha", "Wiki"',
      'Use X-Ray project #8, X-Ray project #5','Use project 8 and Xray project "Alpha"',
      'Use project 8, also use project 5','Use project 8, then switch to #5',
      'Use X-Ray project. Check the notes.','Use project, check the notes.',
      'Use X-Ray project#8. Read.','Use X-Ray project: check the notes.',
      'Use project "wiki", read.','Use project 8.\n#5. Read.','Use project 8, 5. Read.']){
      await prompt('Use X-Ray project #1')
      assert.match(await prompt(text),/invalid|ambiguous|one project/i,text)
      assert.equal((await tool('Read')).permissionDecision,'deny',text)
    }
    await prompt('Use X-Ray project #1')
    for(const text of ['Use project files as input.','Use project-specific settings.','> Use project 8.']){
      assert.match(await prompt(text),/session project #1\b/,text)
    }
  })
}
test('Claude replies accept a project only at the start of the typed response',async t=>{
  const {prompt,tool}=await desktop(t,'claude')
  const quote='<!-- reply 1 -->\n> Use X-Ray project #5\n>\n> More quoted text\n\n'
  for(const text of [quote,quote+'Other text\nUse project 5',quote+'```\nUse project 5\n```',
    quote+'[Pasted text]\nUse project 5',quote+'<!-- attachment -->\nUse project 5',
    '<!-- reply 1 -->\nUse project 5', 'Context\n'+quote+'Use project 5',
    '<!-- reply 1 -->\n> Use project 5\n\n> Use project 8',quote+'Just a note\n'+quote+'Use project 5']){
    assert.match(await prompt(text),/ask which project/)
    assert.equal((await tool('Read')).permissionDecision,'deny')
  }
  assert.match(await prompt(quote+'use project 8'),/session project #8\b/)
  assert.notEqual((await tool('Read'))?.permissionDecision,'deny')
  assert.match(await prompt(quote),/session project #8\b/)
  assert.match(await prompt(quote+'Other text\nUse project 5'),/session project #8\b/)
  assert.match(await prompt((quote+'Use X-Ray project #5. Check my work.').replaceAll('\n','\r\n')),/session project #5\b/)
  assert.match(await prompt(quote+'<!-- reply 2 -->\n> Next\n\nUse X-Ray project "Wiki". Read.'),/session project #8\b/)
  assert.match(await prompt(quote+'Use project 5 and use project 8'),/invalid|ambiguous/i)
  assert.match(await (await desktop(t,'codex')).prompt(quote+'Use project 5'),/ask which project/)
})

const forward=body=>'Another Claude session sent a message:\n<cross-session-message from="session" from-name="Helper">\n'+body+'\n</cross-session-message>\n\nUse project 1'
const launch=body=>'Background (from the session that started this one):\nUse project 1\n\nTask:\n'+body
test('Claude accepts explicit project changes in forwarded messages and launch tasks',async t=>{
  const {prompt,tool}=await desktop(t,'claude')
  for(const text of [forward('Notes\nUse project 8'),forward('> Use project 8'),forward('No selection'),
    'Here is an example:\n'+forward('Use project 8'),forward('Use project 8').split('</cross')[0],
    launch('Read the notes.'),launch('Example\nUse project 8'),'<tool_result>\n'+forward('Use project 8')+'\n</tool_result>']){
    assert.match(await prompt(text),/ask which project/)
  }
  assert.match(await prompt(forward('Use X-Ray project #8. Check job #5.\n\nContinue.')),/session project #8\b/)
  assert.notEqual((await tool('Read'))?.permissionDecision,'deny')
  assert.match(await prompt(forward('Use project 5').replaceAll('\n','\r\n')),/session project #5\b/)
  assert.match(await prompt(forward('<!-- reply 1 -->\n> Use project 1\n\nUse project 8')),/session project #8\b/)
  assert.match(await prompt(launch('Use project 5. Read.')),/session project #5\b/)
  assert.match(await prompt('<system-reminder>\nContext\n</system-reminder>\n\n'+launch('Use project 8')),/session project #8\b/)
  assert.match(await prompt(forward('Use project 999')),/project #999 not found/i)
  assert.equal((await tool('Read')).permissionDecision,'deny')
  assert.match(await (await desktop(t,'codex')).prompt(forward('Use project 8')),/ask which project/)
})

async function launchedChat(t){
  const {opts,data}=await fixture(t)
  const parent=randomUUID(),child=randomUUID()
  const claudeDir=join(opts.dir,'config'),project=join(claudeDir,'projects','fixture')
  await mkdir(project,{recursive:true})
  const file=join(project,child+'.jsonl')
  const record={type:'derived-from',v:1,sessionId:child,sessions:[{type:'claude_code_session',id:parent,via:'launch',started:child}]}
  const send=async(event,fields={},scope={},harness='claude')=>(await handle(harness,{
    session_id:child,transcript_path:file,hook_event_name:event,tool_name:'Read',...fields
  },{...opts,projectId:undefined,jobId:undefined,claudeDir,...scope})).hookSpecificOutput
  const choose=id=>chooseProject('claude',parent,id,opts)
  const write=(row=record)=>writeFile(file,JSON.stringify(row)+'\n'+JSON.stringify({type:'user',prompt:'Use project 2'})+'\n')
  return {file,record,send,choose,write,data,child,parent,opts}
}

test('Claude first tool inherits a launch project even when metadata appeared after both earlier hooks',async t=>{
  const {send,choose,write,data}=await launchedChat(t)
  await choose(1)
  assert.match((await send('SessionStart')).additionalContext,/ask which project/)
  assert.match((await send('UserPromptSubmit',{prompt:launch('Review.')})).additionalContext,/ask which project/)
  await write()
  const first=await send('PreToolUse')
  assert.notEqual(first?.permissionDecision,'deny')
  assert.match(first.additionalContext,/session project #1\b/)
  await choose(2)
  assert.match((await send('UserPromptSubmit',{prompt:'Continue.'})).additionalContext,/session project #1\b/)
  assert.equal((await send('PreToolUse',{}, {projectId:2,jobId:7})).permissionDecision,'deny')
  data.allowed=false
  assert.equal((await send('PreToolUse',{tool_name:'Bash'})).permissionDecision,'deny')
  assert.equal((await send('PreToolUse',{}, {projectId:1,jobId:7})).permissionDecision,'deny')
  assert.match((await send('UserPromptSubmit',{prompt:forward('Use project 2')})).additionalContext,/session project #2\b/)
  assert.match((await send('UserPromptSubmit',{prompt:forward('Use project 99')})).additionalContext,/not found/i)
  assert.equal((await send('PreToolUse')).permissionDecision,'deny')
})

test('Claude launch metadata is bound to the first record, session and app directory',async t=>{
  const {file,record,send,choose,write,opts}=await launchedChat(t)
  await write()
  assert.equal((await send('PreToolUse')).permissionDecision,'deny')
  await choose(1)
  const link=record.sessions[0]
  for(const row of [{...record,v:2},{...record,type:'user'},{...record,sessionId:randomUUID()},
    {...record,sessions:[{...link,started:randomUUID()}]}, {...record,sessions:[{...link,via:'fork'}]},
    {...record,sessions:[link,link]}, {...record,sessions:[{...link,type:'unknown'}]}]){
    await write(row)
    assert.equal((await send('PreToolUse')).permissionDecision,'deny')
  }
  for(const text of ['broken\n','{"type":"user"}\n',' '.repeat(16384)]){
    await writeFile(file,text+JSON.stringify(record)+'\n')
    assert.equal((await send('PreToolUse')).permissionDecision,'deny')
  }
  await write()
  assert.equal((await send('PreToolUse',{}, {},'codex')).permissionDecision,'deny')
  assert.equal((await send('PreToolUse',{transcript_path:file+'.other'})).permissionDecision,'deny')
  assert.equal((await send('PreToolUse',{}, {claudeDir:join(opts.dir,'elsewhere')})).permissionDecision,'deny')
  const first=await send('SessionStart')
  assert.match(first.additionalContext,/session project #1\b/)
  assert.match((await send('UserPromptSubmit',{prompt:forward('Use project 2')})).additionalContext,/session project #2\b/)
  assert.notEqual((await send('PreToolUse'))?.permissionDecision,'deny')
})

test('an explicit Claude choice wins when the first tool and launch run concurrently',async t=>{
  const {send,choose,write}=await launchedChat(t)
  await choose(1)
  await write()
  await Promise.all([send('PreToolUse'),send('UserPromptSubmit',{prompt:forward('Use project 2')}),send('SessionStart')])
  assert.match((await send('UserPromptSubmit',{prompt:'Continue.'})).additionalContext,/session project #2\b/)
})

test('desktop selections and rejections stay separate even with the same chat ID',async t=>{
  const {run}=await fixture(t)
  const turn=async(app,prompt)=>(await run(app,{session_id:'shared',prompt})).hookSpecificOutput.additionalContext
  assert.match(await turn('claude','Use project 1, read.'),/session project #1\b/)
  assert.match(await turn('codex','Continue'),/ask which project/)
  assert.match(await turn('codex','Use X-Ray project "Beta". Read.'),/session project #2\b/)
  assert.match(await turn('claude','Use project #99'),/project #99 not found/i)
  assert.match(await turn('codex','Continue'),/session project #2\b/)
  assert.match(await turn('claude','Continue'),/project #99 not found/i)
})
test('job tools recheck exact IDs and preserve host errors without retaining scope',async t=>{
  const {opts,data}=await fixture(t)
  const {succeed,fail}=await import('../governance/node_modules/effect/dist/Effect.js')
  const hooks={}
  const registry={hook:(name,fn)=>{hooks[name]=fn}}
  const check=(h,id,tool,scope)=>inspect(h,id,tool,{...opts,...scope})
  await connector(check).setup({tool:registry,permission:registry,session:registry})
  const action=jobAction(check)
  const input={projectId:1,jobId:17,tool:'shell',input:{command:'fixture'}}
  let calls=0
  const ctx={sessionID:'chat',tool:{call:()=>{calls++;return succeed({content:'ok',output:{code:0}})}}}
  const response=await action.execute(input,ctx)
  assert.equal(response.content,'ok')
  assert.equal('output' in response,false)
  await assert.rejects(hooks['execute.before']({sessionID:'chat',tool:'shell'}),/xray_action/)
  data.allowed=false
  await assert.rejects(action.execute(input,ctx),/Stopped/)
  assert.equal(calls,1)
  data.allowed=true
  ctx.tool.call=()=>fail(Error('Host denied'))
  await assert.rejects(action.execute({...input,projectId:2,jobId:18},ctx),/Host denied/)
})
test('follow-up proposals use only explicit projects and jobs',async t=>{
  const {opts}=await fixture(t)
  const ctx={sessionID:'chat'}
  const job={id:31,projectId:1,status:'inprogress',archived:false}
  const writes=[]
  opts.rpc=async (name,args)=>{
    if(name==='list_projects')return [{id:1,active:true}]
    if(name==='list_jobs')return [job,{id:32,projectId:1,status:'planned',archived:false}]
    if(name==='update_job_status'){writes.push(args);return {status:'approved',jobId:32}}
    if(name==='create_job'){writes.push(args);return {status:'pending',requestId:1}}
    assert.fail(name)
  }
  const tool=followUpTool(opts)
  const proposal={action:'propose',title:'Next',plan:'Requested'}
  await assert.rejects(tool.execute(proposal,ctx),/projectId/)
  await assert.rejects(tool.execute({...proposal,projectId:2},ctx),/projectId/)
  job.status='done'
  await assert.rejects(tool.execute({action:'delete_job',projectId:1},ctx),/Expected/)
  assert.equal(writes.length,0)
  await tool.execute({...proposal,projectId:1},ctx)
  assert.deepEqual(writes,[{title:'Next',plan:'Requested',projectId:1,status:'inprogress'}])
  await assert.rejects(tool.execute({action:'start',projectId:1,jobId:31},ctx),/planned/)
  await tool.execute({action:'start',projectId:1,jobId:32},{sessionID:'other'})
  assert.deepEqual(writes[1],{id:32,projectId:1,status:'inprogress'})
})
test('OpenCode public reports require the matching chat choice and execution approval',async t=>{
  const {opts,data}=await fixture(t)
  const tool=followUpTool(opts)
  const ctx={sessionID:'selected chat'}
  const report={kind:'step',revision:3,eventId:'88373fc7-49e6-4bfa-b570-114d7997f882',step:'Check totals',next:'Compare counts'}
  const input={action:'report',projectId:1,jobId:4,report}
  data.sent=[]
  await assert.rejects(tool.execute(input,ctx),/project/)
  await chooseProject('opencode',ctx.sessionID,1,opts)
  await assert.rejects(tool.execute(input,{sessionID:'other chat'}),/project/)
  await assert.rejects(tool.execute({...input,projectId:2},ctx),/project/)
  for(const extra of [{id:3},{projectId:2},{session:'fake'},{kind:'tool'},{prompt:'hidden'}])
    await assert.rejects(tool.execute({...input,report:{...report,...extra}},ctx),/scoped/)
  data.allowed=false
  await assert.rejects(tool.execute(input,ctx),/not approved/)
  assert.equal(data.sent.length,0)
  data.allowed=true
  await tool.execute(input,ctx)
  assert.deepEqual(data.sent,[{...report,projectId:1,id:4}])
})
test('classifications are conservative and X-Ray has an exact allowlist',()=>{
  assert.equal(classify('Agent'),'delegate')
  assert.equal(classify('apply_patch'),'edit')
  assert.equal(classify('mcp__xray_panel__list_jobs'),'panel')
  for(const prefix of ['mcp__xray_panel__','mcp__xray-panel__','xray_panel_']){
    assert.equal(classify(prefix+'get_selected_jobs'),'other')
    assert.equal(classify(prefix+'clear_selection'),'other')
  }
  assert.equal(classify('mcp__xray_panel__edit_job'),'panel')
  assert.equal(classify('xray_panel_edit_job'),'panel')
  assert.equal(classify('xray_panel_edit_job_extra'),'other')
  assert.equal(classify('patch'),'edit')
  assert.equal(classify('mcp__xray_panel__set_job_progress'),'panel')
  assert.equal(classify('mcp__xray_panel__report_job_activity'),'panel')
  assert.equal(classify('xray_panel_get_job_activity'),'panel')
  assert.equal(classify('xray_panel_report_job_activity_extra'),'other')
  for(const prefix of ['mcp__xray_panel__','mcp__xray-panel__','xray_panel_']){
    assert.equal(classify(prefix+'decide_gap'),'panel')
    assert.equal(classify(prefix+'import_gap'),'panel')
    assert.equal(classify(prefix+'decide_gap_extra'),'other')
    assert.equal(classify(prefix+'gap_weights'),'other')
  }
  assert.equal(classify('mcp__xray_panel__list_jobs_extra'),'other')
  assert.equal(classify('Bash'),'command')
  assert.equal(classify('Read'),'read')
})

test('only explicitly authorized tool categories reach activity, with failures bound to their own revision',async t=>{
  const {opts,data}=await fixture(t)
  const {succeed,fail}=await import('../governance/node_modules/effect/dist/Effect.js')
  const action=jobAction((h,id,tool,scope)=>inspect(h,id,tool,{...opts,...scope}))
  const input={projectId:1,jobId:7,tool:'shell',input:{command:'private command'}}
  const ctx={sessionID:'private chat',tool:{call:()=>succeed({content:'private output',metadata:{exit:1}})}}
  data.sent=[]
  data.activity={automatic:false,revision:9,kind:'start'}
  await action.execute(input,ctx)
  assert.equal(data.sent.length,0)
  data.activity.automatic=true
  data.allowed=false
  await assert.rejects(action.execute(input,ctx),/Stopped/)
  assert.equal(data.sent.length,0)
  data.allowed=true
  await action.execute(input,ctx)
  assert.deepEqual(data.sent.map(a=>[a.projectId,a.id,a.kind,a.action,a.revision]),[[1,7,'tool','command',9],[1,7,'toolFailure','command',10]])
  assert.equal(new Set(data.sent.map(a=>a.eventId)).size,2)
  assert.doesNotMatch(JSON.stringify(data.sent),/private|shell|session/)
  data.activity={automatic:true,revision:15,kind:'milestone',updatedAt:new Date().toISOString()}
  ctx.tool.call=()=>fail(Error('Host denied the private command'))
  await assert.rejects(action.execute(input,ctx),/Host denied/)
  assert.deepEqual(data.sent.slice(2).map(a=>[a.revision,a.kind]),[[15,'toolFailure']])
  data.lost=true
  data.activity.updatedAt=new Date(Date.now()-610_000).toISOString()
  ctx.tool.call=()=>succeed({content:'original',metadata:{exit:0}})
  assert.equal((await action.execute(input,ctx)).content,'original')
  assert.equal(data.sent.length,4)
  data.offline=true
  await assert.rejects(action.execute(input,ctx),/unavailable/)
  assert.equal(data.sent.length,4)
})

test('recovery after context reset is advisory, per project and chat, and parallel calls still get checked',async t=>{
  const {opts,data}=await fixture(t)
  data.activity={automatic:false,revision:8,kind:'step',step:'private step'}
  await chooseProject('opencode','first',1,opts)
  await chooseProject('opencode','second',1,opts)
  const run=(id='first')=>inspect('opencode',id,null,opts).then(r=>r.context)
  const results=await Promise.all(Array.from({length:16},()=>inspect('opencode','first','read',{...opts,projectId:1,jobId:12})))
  assert.equal(results.filter(r=>r.allowed).length,16)
  assert.match(await run(),/project #1: #12/)
  assert.match(await run(),/get_job_activity/)
  assert.doesNotMatch(await run(),/private step/)
  assert.doesNotMatch(await run('second'),/#12/)
  await chooseProject('opencode','first',2,opts)
  assert.doesNotMatch(await run(),/#12/)
  await chooseProject('opencode','first',1,opts)
  data.allowed=false
  assert.equal((await inspect('opencode','first','read',{...opts,projectId:1,jobId:12})).allowed,false)
})

test('CLI hooks check in only for an explicit job and do not copy any command',async t=>{
  const {opts,data,input}=await fixture(t)
  data.sent=[]
  data.activity={automatic:true,revision:23,kind:'resume'}
  const tool={...input,hook_event_name:'PreToolUse',tool_name:'Bash',tool_input:{command:'private input'}}
  for(const h of ['codex','claude']){
    await handle(h,tool,opts)
    await handle(h,tool,{...opts,projectId:1,jobId:9})
    await handle(h,{...tool,tool_name:'mcp__xray_panel__report_job_activity'},{...opts,projectId:1,jobId:9})
  }
  assert.deepEqual(data.sent.map(a=>[a.id,a.action,a.revision]),[[9,'command',23],[9,'command',23]])
  assert.doesNotMatch(JSON.stringify(data.sent),/private|Bash|fixture/)
})
