import test from 'node:test'
import assert from 'node:assert/strict'
import {freshness,currentPage} from '../frontend/src/activityState.js'
import {createPanel} from '../frontend/src/panel.js'

test('reconnect requests a full board even when the saved revision has not changed',async()=>{
  let view
  const calls=[]
  const board={projectId:1,revision:2,jobs:[{id:14}]}
  const panel=createPanel(async path=>{
    calls.push(path)
    if(calls.length===2)throw Error('offline')
    if(calls.length===1)return board
    return {...board,activity:{14:{revision:3}}}
  },next=>{view=next})
  await panel.refresh()
  await panel.refresh()
  assert.ok(view.offline)
  await panel.refresh()
  assert.deepEqual(calls,['/board','/board?projectId=1&since=2','/board?projectId=1'])
  assert.equal(view.offline,false)
  assert.equal(view.board.activity[14].revision,3)
})

test('stale and delayed activity is distinct from an offline board and revoked authorization',()=>{
  const now=Date.parse('2026-12-20T12:00:00Z')
  const job={status:'inprogress',activity:{authorized:true}}
  assert.match(freshness(job,now),/No step/)
  job.activity.updatedAt=new Date(now).toISOString()
  assert.equal(freshness(job,now+599_999),'')
  assert.match(freshness(job,now+600_000),/Stale/)
  job.activity.delayed=true
  job.activity.reportedAt=new Date(now-120_001).toISOString()
  assert.match(freshness(job,now),/Delayed/)
  assert.match(freshness(job,now+480_000),/Stale/)
  job.activity.authorized=false
  assert.match(freshness(job,now),/approval/)
  job.status='paused'
  assert.equal(freshness(job,now),'')
  job.offline=true
  assert.match(freshness(job,now),/Offline/)
})

test('history pages must match both job keys and both versions',()=>{
  const job={projectId:1,id:14,activity:{revision:101,planRevision:70}}
  const page={projectId:1,jobId:14,revision:101,planRevision:70}
  assert.equal(currentPage(page,job),true)
  for(const key of Object.keys(page))assert.equal(currentPage({...page,[key]:page[key]-1},job),false)
  assert.equal(currentPage(null,job),false)
})
