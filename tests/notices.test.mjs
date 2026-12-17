import { test } from 'node:test'
import assert from 'node:assert/strict'
import {changes,quietGate,softTone} from '../frontend/src/notices.js'

const job={id:13,title:'Sample',notes:[],status:'planned',selected:false}
const board={projectId:1,jobs:[job],projects:[],ideas:[],pending:[]}
test('initial load, unchanged polls and project switches do not replay data',()=>{
  assert.deepEqual(changes(undefined,board),[])
  assert.deepEqual(changes(board,structuredClone(board)),[])
  assert.deepEqual(changes(board,{...board,projectId:2,jobs:[]}).map(e=>e.title),['Project opened'])
})
test('job, note, approval and selection events are scoped',()=>{
  const next={...board,jobs:[{...job,selected:true,status:'blocked',notes:[{id:'1',kind:'blocker'}]}],
    ideas:[{id:1,text:'idea'}],pending:[{id:4,operation:'create_job',args:{title:'new'}}]}
  assert.deepEqual(changes(board,next).map(e=>e.tone),['waiting','idea','danger','danger','quiet'])
  const updated=structuredClone(next)
  updated.jobs[0].notes[0].resolvedAt='now'
  assert.equal(changes(next,updated)[0].title,'Blocker resolved')
  assert.equal(changes(board,{...board,jobs:[]})[0].title,'Job removed')
})
test('one wave per burst, no periodic sound even during a long burst',()=>{
  const gate=quietGate()
  assert.ok(gate(0))
  for(let i=1;i<=480;i++)assert.equal(gate(i*250),false)
  assert.equal(gate(120499),false)
  assert.ok(gate(120999))
})
test('low notification tone fades to silence and stays below the peak ceiling',()=>{
  for(const rate of [44100,48000]){
    const data=softTone(rate)
    const cycles=data.filter((x,i)=>x>0 && data[i-1]<=0).length
    assert.ok(Math.abs(cycles/.48-147)<3)
    assert.ok(data.length<=rate*.5)
    const rms=Math.sqrt(data.reduce((sum,n)=>sum+n*n,0)/data.length)
    assert.ok(rms>.001 && rms<.01)
    assert.ok(data.every(n=>Math.abs(n)<.0451))
    assert.ok(Math.abs(data[0])+Math.abs(data.at(-1))<1e-8)
  }
})

test('waiting approvals surface on first load and project switch without replaying every refresh',()=>{
  const pending=[{id:25,operation:'create_job',args:{title:'Reading report'}}]
  const waiting={...board,pending}
  for(const previous of [undefined,{...board,projectId:2}]){
    const alerts=changes(previous,waiting)
    assert.equal(alerts.length,1)
    assert.equal(alerts[0].approvalId,25)
    assert.match(alerts[0].detail,/Reading report/)
  }
  assert.deepEqual(changes(waiting,structuredClone(waiting)),[])
})
