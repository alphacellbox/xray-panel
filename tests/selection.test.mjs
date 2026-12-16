import {test} from 'node:test'
import assert from 'node:assert/strict'
import {createPanel} from '../frontend/src/panel.js'

const board = { projectId:1, revision: 1, version: 0, jobs:[{id:1},{id:2}] }
test('rapid edits serialize and never lose the latest click', async()=>{
  const writes=[]
  let unlock, current=board, view
  const panel=createPanel(async (url,method,input)=>{
    if(!method)return current
    writes.push(input)
    if(!input.version)await new Promise(resolve=>{unlock=resolve})
    current={...current,version:input.version+1,jobs:current.jobs.map(j=>({...j,selected:input.ids.includes(j.id)}))}
    return {ids:input.ids,version:current.version}
  },v=>{view=v})
  await panel.refresh()
  const first=panel.choose([1])
  await panel.choose([1,2])
  await panel.choose([2])
  assert.equal(writes.length,1)
  unlock()
  await first
  assert.deepEqual(writes,[{projectId:1,ids:[1],version:0},{projectId:1,ids:[2],version:1}])
  assert.deepEqual([...view.selected],[2])
  assert.equal(view.saving,false)
})
for(const status of [409,500])test('HTTP '+status+' shows persistent feedback and refreshes',async()=>{
  let view
  const panel=createPanel(async (path,method)=>{
    if(method)throw Object.assign(new Error(),{status})
    return board
  },v=>{view=v})
  await panel.refresh()
  await panel.choose([1])
  await panel.refresh()
  assert.ok(view.error)
  assert.equal(view.selected.size,0)
})
test('a delayed poll cannot revert a later save',async()=>{
  let release,view,count=0
  const panel=createPanel(async (path,method)=>{
    if(method)return {version:1,ids:[2]}
    if(++count===2)return new Promise(resolve=>{release=resolve})
    return count===1?board:{...board,version:1,jobs:[{id:2,selected:true}]}
  },v=>{view=v})
  await panel.refresh()
  const poll=panel.refresh()
  await panel.choose([2])
  release(board)
  await poll
  assert.deepEqual([...view.selected],[2])
})

test('switch ignores an old poll and scopes new selections',async()=>{
  let release,view,count=0,write
  const panel=createPanel(async (path,method,input)=>{
    if(method==='POST')return
    if(method==='PUT'){write=input;return input}
    if(++count===2)return new Promise(resolve=>{release=resolve})
    return count===1?board:{...board,projectId:2,jobs:[{id:3}]}
  },v=>{view=v})
  await panel.refresh()
  const poll=panel.refresh()
  await panel.change('/project',{targetProjectId:2},1)
  release(board)
  await poll
  assert.equal(view.board.projectId,2)
  await panel.choose([3])
  assert.equal(write.projectId,2)
})
