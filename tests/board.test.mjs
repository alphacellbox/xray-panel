import {test} from 'node:test'
import assert from 'node:assert/strict'
import {createPanel} from '../frontend/src/panel.js'

const board = {projectId:1, revision:1, jobs:[{id:1,plan:'Original'}]}
const path = '/jobs/1/action'
const edit = {action:'edit_job',plan:'Updated',revision:1}
const saved = {...board,revision:2,jobs:[{id:1,plan:edit.plan}]}

test('one job action at a time, with no extra write or job selection state',async()=>{
  let release,view
  const writes=[]
  const panel=createPanel(async(url,method,input)=>{
    if(!method)return writes.length?saved:board
    writes.push({url,method,input})
    await new Promise(resolve=>{release=resolve})
  },v=>{view=v})
  await panel.refresh()
  assert.equal('choose' in panel,false)
  assert.equal('selected' in view,false)
  const first=panel.change(path,edit,1)
  assert.equal(view.changing,true)
  assert.equal(await panel.change(path,edit,1),false)
  await panel.refresh()
  assert.equal(view.board,board)
  release()
  assert.equal(await first,true)
  assert.deepEqual(writes,[{url:path,method:'POST',input:{...edit,projectId:1}}])
  assert.equal(view.board,saved)
  assert.equal(view.changing,false)
})

for(const status of [409,500])test('HTTP '+status+' refreshes and keeps feedback until dismissed',async()=>{
  let view,attempted=false
  const panel=createPanel(async(url,method)=>{
    if(!method)return attempted?saved:board
    attempted=true
    throw Object.assign(new Error(),{status})
  },v=>{view=v})
  await panel.refresh()
  assert.equal(await panel.change(path,edit,1),false)
  assert.equal(view.board,saved)
  await panel.refresh()
  assert.match(view.error,status===409?/Board changed/:/Could not confirm/)
  panel.dismiss()
  assert.equal(view.error,'')
})

for(const switchProject of [false,true])test('late poll cannot undo '+(switchProject?'project switch':'plan edit'),async()=>{
  const next=switchProject?{...saved,projectId:2,jobs:[]}:saved
  let release,view,count=0
  const panel=createPanel(async(url,method)=>{
    if(method)return
    if(++count===2)return new Promise(resolve=>{release=resolve})
    return count===1?board:next
  },v=>{view=v})
  await panel.refresh()
  const poll=panel.refresh()
  assert.equal(await (switchProject?panel.change('/project',{targetProjectId:2},1):panel.change(path,edit,1)),true)
  release(board)
  await poll
  assert.equal(view.board,next)
  if(switchProject)assert.equal(await panel.change(path,edit,1),false)
})

test('unchanged polls keep the snapshot and offline boards refuse writes',async()=>{
  let view
  const requests=[]
  const panel=createPanel(async url=>{
    requests.push(url)
    if(requests.length===2)return null
    if(requests.length===3)throw Error('Disconnected')
    return board
  },v=>{view=v})
  await panel.refresh()
  await panel.refresh()
  assert.equal(view.board,board)
  await panel.refresh()
  assert.equal(view.offline,true)
  assert.equal(await panel.change(path,edit,1),false)
  assert.equal(view.board,board)
  assert.deepEqual(requests,['/board','/board?since=1','/board?since=1'])
})
