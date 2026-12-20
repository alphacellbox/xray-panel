import { test } from 'node:test'
import assert from 'node:assert/strict'
import {changes,quietGate,softTone,projectAlert,desktopAlert} from '../frontend/src/notices.js'

test('desktop notices require a hidden tab and permission; use project labels and distinct event IDs',()=>{
  const sent=[]
  const host={document:{hidden:false},Notification:class {
    static permission='granted'
    constructor(title,options){sent.push({title,...options})}
  }}
  const row={id:7,projectId:4,projectName:'Other',operation:'update_job_status',detail:'blocked',jobId:56}
  desktopAlert(projectAlert(row),host)
  host.document.hidden=true
  host.Notification.permission='denied'
  desktopAlert(projectAlert(row),host)
  assert.equal(sent.length,0)
  host.Notification.permission='granted'
  desktopAlert(projectAlert(row),host)
  desktopAlert(projectAlert({...row,id:8,detail:'done'}),host)
  assert.equal(sent[0].title,'Other (#4)')
  assert.match(sent[0].body,/blocked.*#56/)
  assert.match(sent[1].body,/done/)
  assert.notEqual(sent[0].tag,sent[1].tag)
})

test('a transfer names the receiving project and identifies the moved job',()=>{
  const event=projectAlert({id:9,operation:'move_job',projectId:2,projectName:'QA',jobId:42,title:'Check forms'})
  assert.equal(event.project,'QA (#2)')
  assert.equal(event.title,'Job moved to this project')
  assert.equal(event.detail,'Job #42 · Check forms')
  assert.equal(event.approvalId,null)
})

const job={id:13,title:'Sample',notes:[],status:'planned'}
const board={projectId:1,jobs:[job],projects:[],ideas:[],pending:[]}
test('initial load, unchanged polls and project switches do not replay data',()=>{
  assert.deepEqual(changes(undefined,board),[])
  assert.deepEqual(changes(board,structuredClone(board)),[])
  assert.deepEqual(changes(board,{...board,projectId:2,jobs:[]}).map(e=>e.title),['Project opened'])
})
test('global approval shows its project once across dashboard switches',()=>{
  const next={...board,pending:[{id:9,projectId:2,projectName:'Second',operation:'create_job',args:{title:'Test'}}]}
  assert.match(changes(board,next)[0].detail,/Second \(#2\).*#9/)
  assert.equal(changes(next,{...next,projectId:2}).some(e=>e.approvalId),false)
})
test('legacy selection flags do not produce notices',()=>{
  assert.deepEqual(changes(board,{...board,jobs:[{...job,selected:true,selectedAt:'now'}]}),[])
})
test('job, note and approval events are scoped',()=>{
  const next={...board,jobs:[{...job,status:'blocked',notes:[{id:'1',kind:'blocker'}]}],
    ideas:[{id:1,text:'idea'}],pending:[{id:4,operation:'create_job',args:{title:'new'}}]}
  assert.deepEqual(changes(board,next).map(e=>e.tone),['waiting','idea','danger','danger'])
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
