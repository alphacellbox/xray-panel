import {test} from 'node:test'
import assert from 'node:assert/strict'
import {filteredJobs,toggleFilter,filters} from '../frontend/src/filters.js'

const keys=['blocker','workaround','resolved','discovery','finished']
const subset=mask=>keys.filter((_,i)=>mask & (1<<i))
const jobs=[]
for(let id=0;id<32;id++){
  if((id&6) && !(id&1)) continue
  const notes=[]
  if(id&1) notes.push({kind:'blocker',id:'1',resolvedAt:id&4?'today':null})
  if(id&2) notes.push({kind:'workaround',blockerId:'1'})
  if(id&8) notes.push({kind:'discovery'})
  jobs.push({id,status:id&16?'done':'inprogress',notes})
}
test('every combination of five job filters matches all and only qualifying jobs',()=>{
  assert.deepEqual(Object.keys(filters).filter(k=>k && k!=='idea'),keys)
  for(let mask=0;mask<32;mask++){
    const active=subset(mask).reduce(toggleFilter,[])
    const expected=jobs.filter(j=>(j.id&mask)===mask)
    assert.deepEqual(filteredJobs(jobs,active),expected,active.join('+'))
    assert.deepEqual(filteredJobs(jobs,[...active].reverse()),expected)
    assert.deepEqual(toggleFilter(active,''),[])
  }
})
test('remove one filter, switch to ideas and back',()=>{
  const active=['blocker','workaround','resolved']
  assert.deepEqual(toggleFilter(active,'workaround'),['blocker','resolved'])
  assert.deepEqual(toggleFilter(active,'idea'),['idea'])
  assert.deepEqual(toggleFilter(['idea'],'resolved'),['resolved'])
})

test('Backlog is independent from the workflow, Ideas and Archived',()=>{
  for(const key of ['blocker','finished','idea','archived']){
    assert.deepEqual(toggleFilter([key],'backlog'),['backlog'])
    assert.deepEqual(toggleFilter(['backlog'],key),[key])
  }
})

test('Overview is separate from projects, combined filters and other views',()=>{
  for(const active of [['idea'],['archived'],['backlog'],['blocker','finished']]){
    assert.deepEqual(toggleFilter(active,'overview'),['overview'])
    assert.deepEqual(toggleFilter(['overview'],active[0]),[active[0]])
  }
  assert.deepEqual(toggleFilter(['overview'],'overview'),[])
})
