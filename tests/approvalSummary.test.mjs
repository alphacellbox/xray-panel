import test from 'node:test'
import assert from 'node:assert/strict'
import {describeApproval} from '../frontend/src/approvalSummary.js'

function describe(operation,args={},snapshot={}) {
  const proposal=Object.freeze({operation,projectId:9,projectName:'Review',currentTitle:'Report',
    currentStatus:'planned',authorized:false,args:Object.freeze({id:147,...args}),...snapshot})
  const result=describeApproval(proposal)
  assert.ok(result.action && result.impact)
  assert.doesNotMatch(JSON.stringify(result),/\b(?:undefined|null|NaN)\b|\uFFFD/)
  return result
}

test('project and job creation distinguish planning from permission to start',()=>{
  const project=describe('create_project',{name:'New site'})
  assert.deepEqual(project.types,['Create'])
  assert.match(project.action,/New site/)
  assert.match(project.impact,/tab stays here/)
  for(const [value,label] of [['planned','Planned'],['backlog','Backlog'],['paused','On pause'],['blocked','In progress']]) {
    const planned=describe('create_job',{title:'Plan launch',status:value,plan:'Long plan '.repeat(100)})
    assert.deepEqual(planned.types,['Create'])
    assert.equal(planned.change,label)
    assert.match(planned.impact,/without granting/)
    assert.doesNotMatch(JSON.stringify(planned),/Long plan/)
  }
  const start=describe('create_job',{title:'Start now',status:'inprogress'})
  assert.deepEqual(start.types,['Create','Start'])
  assert.match(start.impact,/immediately/)
})

test('edits show the first actual difference, full title and any loss of permission',()=>{
  const same='A long introduction. '.repeat(350)
  const args={title:'New title',currentTitle:'Old proposal title',plan:same+'keep 🟢'+' text'.repeat(200)}
  const edit=describe('edit_job',args,{currentPlan:same+'keep 🔴'+' text'.repeat(200),authorized:true})
  assert.deepEqual(edit.types,['Edit','Permissions'])
  assert.match(edit.action,/#147/)
  assert.match(edit.change,/Report → New title/)
  assert.match(edit.change,/🔴.*→.*🟢/)
  assert.ok(edit.change.length<200)
  assert.match(edit.impact,/Revokes/)
  const unchanged=describe('edit_job',{plan:'Same'},{currentPlan:'Same'})
  assert.equal(unchanged.change,'Plan unchanged')
  assert.deepEqual(unchanged.types,['Edit'])
  assert.match(describe('edit_job',{plan:'one  two'},{currentPlan:'one two'}).change,/formatting/)
  assert.match(describe('edit_job',{plan:'before plus'},{currentPlan:'before'}).change,/before” → “before plus/)
})

test('plan edit summaries use the execution decision from the request project',()=>{
  const job={authorized:true,currentStatus:'running',currentPlan:'First'}
  const keep=describe('edit_job',{plan:'Second'},{...job,keepsExecution:true})
  assert.deepEqual(keep.types,['Edit'])
  assert.match(keep.impact,/stays approved and running/)
  const stop=describe('edit_job',{plan:'Second'},{...job,keepsExecution:false})
  assert.deepEqual(stop.types,['Edit','Permissions'])
  assert.match(stop.impact,/Revokes/)
  const idle=describe('edit_job',{plan:'Second'},{...job,authorized:false,keepsExecution:false})
  assert.match(idle.impact,/separate approval/)
})

test('starting, reauthorizing, pausing and blocked status use the real outcome',()=>{
  const start=describe('update_job_status',{status:'inprogress'})
  assert.deepEqual(start.types,['Start'])
  assert.equal(start.change,'Planned → In progress')
  assert.match(start.action,/Start job #147 — Report/)
  assert.match(start.impact,/begin/)
  for (const currentStatus of ['running','inprogress']) {
    const resume=describe('update_job_status',{status:'inprogress'},{currentStatus})
    assert.deepEqual(resume.types,['Permissions','Start'])
    assert.match(resume.change,/Off → On/)
    const pause=describe('update_job_status',{status:'paused'},{currentStatus,authorized:true})
    assert.deepEqual(pause.types,['Edit','Permissions'])
    assert.equal(pause.change,'In progress → On pause')
    assert.match(pause.impact,/Revokes/)
  }
  const blocked=describe('update_job_status',{status:'blocked'},{resultStatus:'inprogress'})
  assert.equal(blocked.change,'Planned → In progress')
  assert.match(blocked.impact,/No open blocker/)
  const refused=describe('update_job_status',{status:'done'},{resultStatus:'blocked',uncoveredBlockerIds:['8']})
  assert.match(refused.impact,/Done unavailable/)
})

test('updates show estimates and short evidence without claiming to grant access',()=>{
  const progress=describe('set_job_progress',{percent:75,counted:'Three of four'},{currentPercent:0,authorized:true})
  assert.equal(progress.change,'0% → 75% · Three of four')
  assert.match(progress.action,/Publish progress for job #147 — Report/)
  assert.equal(describe('set_job_progress',{percent:null,counted:'No count'},{currentPercent:25}).change,'25% → Unmeasured · No count')
  const activity=describe('report_job_activity',{step:'Reading',completed:'Measured totals'})
  assert.equal(activity.change,'Measured totals')
  const gap=describe('add_gap',{importance:'high',text:'Unseen rows'})
  assert.match(gap.change,/high · Unseen rows/)
  for (const message of [progress,activity,gap]) {
    assert.deepEqual(message.types,['Update'])
    assert.match(message.impact,/permissions stay the same/)
  }
})

test('all gap actions identify the source and keep conversion separate from starting work',()=>{
  const note=describe('import_gap',{sourceNote:'103',text:'Missing rows'})
  assert.match(note.action,/Import GAP: note #103 from job #147/)
  assert.match(note.impact,/Keeps the note and adds one open gap/)
  const gap={gapId:27,importance:'high',text:'Missing rows'}
  for (const [decision,verb] of [['accepted','Accept'],['resolved','Resolve'],['dropped','Drop'],['moved','Turn']]) {
    const review=describe('decide_gap',{...gap,decision},{currentStatus:'done',authorized:true})
    assert.ok(review.action.startsWith(`${verb} gap #27 on job #147`))
    assert.equal(review.change,'high · Missing rows')
    if(decision==='moved') {
      assert.deepEqual(review.types,['Create'])
      assert.match(review.action,/Planned job/)
      assert.match(review.impact,/one linked job.*separate request/)
    } else {
      assert.deepEqual(review.types,['Update'])
      assert.match(review.impact,/removes its penalty.*permissions stay the same/)
    }
  }
})

test('blockers and workarounds warn about reopening and do not promise execution',()=>{
  for (const op of ['add_job_note','add_blocker']) {
    const blocked=describe(op,{text:'Cannot verify',kind:'blocker'},{currentStatus:'done'})
    assert.match(blocked.impact,/Reopens the job as Blocked/)
  }
  const add=describe('add_workaround',{text:'Retry manually',blockerId:'42',outcome:'partial'})
  assert.match(add.change,/Blocker #42 · partial · Retry manually/)
  const failure=describe('update_workaround',{workaroundId:'43',outcome:'failed'},
    {currentOutcome:'successful',currentStatus:'done',resultStatus:'blocked'})
  assert.equal(failure.change,'successful → failed')
  assert.match(failure.impact,/Reopens/)
  const resolve=describe('resolve_blocker',{blockerId:'42',resolution:'Fixed'},
    {currentStatus:'blocked',resultStatus:'inprogress'})
  assert.match(resolve.impact,/without authorizing work/)
})

test('deletion, ideas and old requests identify the affected item and recovery',()=>{
  const remove=describe('delete_job',{},{authorized:true})
  assert.deepEqual(remove.types,['Delete','Permissions'])
  assert.match(remove.action,/Delete job #147 — Report/)
  assert.match(remove.impact,/revokes/)
  assert.match(describe('delete_job').impact,/undo/)
  assert.match(describe('add_idea',{text:'A'.repeat(200)}).action,/…$/)
  for(const [op,from,to] of [['archive_idea','active','Archived'],['restore_idea','archived','Active'],['delete_idea','active','Deleted']]) {
    const idea=describe(op,{ideaId:24,text:'Look again',state:from})
    assert.match(idea.action,/idea #24 — Look again/)
    assert.ok(idea.change.endsWith(`→ ${to}`))
  }
  for(const op of ['retired','move_job'])assert.match(describe(op,{destination:'Old'}).impact,/only be rejected/)
})
