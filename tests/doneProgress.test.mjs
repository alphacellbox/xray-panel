import {test} from 'node:test'
import assert from 'node:assert/strict'
import {doneProgress} from '../frontend/src/doneProgress.js'

const done=(estimate,open=0)=>({status:'done',progress:{estimate,open}})

test('only active Done jobs contribute scores or gaps',()=>{
  const excluded=['planned','backlog','inprogress','running','paused','blocked']
    .map(status=>({...done(10,3),status}))
  const jobs=[...excluded,{...done(10,3),archived:true},done(100),done(80,1)]
  assert.deepEqual(doneProgress(jobs),{measured:2,unmeasured:0,open:1,sum:180,average:90})
})

test('no Done jobs and no measured jobs are distinct from a measured zero',()=>{
  assert.deepEqual(doneProgress([]),{measured:0,unmeasured:0,open:0,sum:0,average:null})
  const unknown=[{status:'done'},done(null,2)]
  assert.deepEqual(doneProgress(unknown),{measured:0,unmeasured:2,open:2,sum:0,average:null})
  assert.deepEqual(doneProgress([...unknown,done(0,1)]),{measured:1,unmeasured:2,open:3,sum:0,average:0})
})

test('use the adjusted card estimates and count open gaps once, including after decisions',()=>{
  const job=done(82,2)
  job.progress.percent=93
  job.progress.penalty=11
  const jobs=[done(100),job,done(null,1)]
  assert.deepEqual(doneProgress(jobs),{measured:2,unmeasured:1,open:3,sum:182,average:91})
  job.progress={percent:93,penalty:1,estimate:92,open:1}
  assert.deepEqual(doneProgress(jobs),{measured:2,unmeasured:1,open:2,sum:192,average:96})
})

test('keep fractional averages and recompute on status or project changes',()=>{
  const jobs=[done(0),done(61),done(100)]
  assert.equal(doneProgress(jobs).average,161/3)
  jobs[2].status='planned'
  assert.equal(doneProgress(jobs).average,30.5)
  assert.equal(doneProgress([done(88)]).average,88)
  assert.equal(doneProgress(jobs).average,30.5)
})
