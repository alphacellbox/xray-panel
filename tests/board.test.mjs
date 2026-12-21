import {test} from 'node:test'
import assert from 'node:assert/strict'
import {createPanel, projectFromUrl, projectUrl} from '../frontend/src/panel.js'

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
  assert.equal(await (switchProject?panel.open(2):panel.change(path,edit,1)),true)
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
  await panel.refresh()
  assert.equal(view.offline,false)
  assert.deepEqual(requests,['/board','/board?projectId=1&since=1','/board?projectId=1&since=1','/board?projectId=1'])
})

const home='http://localhost:5173/?other=keep#section'
function tab(href=home) {
  const location={href}, entries=[href]
  const history={
    replaceState(_,__,url){entries[entries.length-1]=location.href=url},
    pushState(_,__,url){entries.push(location.href=url)},
  }
  return {location,history,entries}
}

test('project links preserve other parameters and reject ambiguous or unsafe IDs',()=>{
  assert.equal(projectFromUrl(home),null)
  assert.equal(projectUrl(124,home),'http://localhost:5173/?other=keep&projectId=124#section')
  assert.equal(projectFromUrl(projectUrl(124,home)),124)
  for (const value of ['', '0','00','01','-1','+2','3.5','0x20','1e3','2&projectId=3','2&projectId=2','9007199254740992'])
    assert.equal(projectFromUrl('https://example.test/?projectId='+value),0,value)
})

test('initial selection replaces the bare URL; switches, history and reload use scoped reads only',async()=>{
  let view
  const browser=tab(), requests=[]
  const load=async(url,method)=>{
    requests.push([url,method])
    const id=projectFromUrl(new URL(url,home)) ?? 1
    return {...board,projectId:id}
  }
  const panel=createPanel(load,v=>{view=v},browser)
  await panel.refresh()
  assert.deepEqual(browser.entries,[projectUrl(1,home)])
  assert.equal(panel.open(1),false)
  assert.equal(panel.open(0),false)
  await panel.open(24)
  assert.deepEqual(browser.entries,[projectUrl(1,home),projectUrl(24,home)])
  assert.equal(view.board.projectId,24)
  for (const id of [1,24]) {
    browser.location.href=projectUrl(id,home)
    await panel.followHistory()
    assert.equal(view.board.projectId,id)
    assert.equal(browser.entries.length,2)
  }
  await createPanel(load,v=>{view=v},browser).refresh()
  assert.equal(view.board.projectId,24)
  assert.deepEqual(requests,['/board','/board?projectId=24','/board?projectId=1','/board?projectId=24','/board?projectId=24'].map(url=>[url,undefined]))
})

test('late switch failures and stale project lists never clear a newer view',async()=>{
  let view, rejectOld, releaseList
  const browser=tab(projectUrl(1,home))
  const choices={projects:[{id:3,name:'Third'}],folders:[]}
  const panel=createPanel(async url=>{
    if(url==='/board?projectId=1')return new Promise((_,reject)=>{rejectOld=reject})
    if(url==='/projects')return new Promise(resolve=>{releaseList=resolve})
    return {...board,...choices,projectId:3}
  },v=>{view=v},browser)
  const old=panel.refresh()
  browser.location.href=projectUrl('bad',home)
  const invalid=panel.followHistory()
  assert.equal(view.unavailable,true)
  await panel.open(3)
  rejectOld(Object.assign(Error(),{status:409}))
  releaseList({projects:[],folders:[]})
  await Promise.all([old,invalid])
  assert.equal(view.board.projectId,3)
  assert.deepEqual(view.projects,choices.projects)
  assert.equal(view.offline,false)
  assert.equal(view.unavailable,false)
})

for(const wrong of ['invalid','deleted','different board'])test(wrong+' link has no writable default and offers safe project choices',async()=>{
  let view
  const browser=tab(projectUrl(wrong==='invalid'?'bad':2,home))
  const choices={projects:[{id:1,name:'Available'}],folders:[{id:1,name:'Group',projectIds:[1]}]}
  const requests=[]
  const panel=createPanel(async(url,method)=>{
    requests.push([url,method])
    if (url==='/projects')return choices
    if (wrong==='deleted' && url==='/board?projectId=2')throw Object.assign(Error(),{status:409})
    return {...board,...choices}
  },v=>{view=v},browser)
  await panel.refresh()
  assert.equal(view.board,undefined)
  assert.equal(view.unavailable,true)
  assert.deepEqual(view.folders,choices.folders)
  assert.equal(await panel.change(path,edit,1),false)
  assert.equal(await panel.change(path,edit,2),false)
  await panel.open(1)
  assert.equal(view.board.projectId,1)
  assert.equal(view.unavailable,false)
  assert.deepEqual(requests,[...(wrong==='invalid'?[]:[['/board?projectId=2',undefined]]),...(wrong==='different board'?[]:[['/projects',undefined]]),['/board?projectId=1',undefined]])
})

test('an older server cannot put the wrong jobs on screen or masquerade as an outage',async()=>{
  const browser=tab(projectUrl(2,home))
  const projects=[{id:1,name:'Original'},{id:2,name:'Requested'}]
  let view,modern=false
  const panel=createPanel(async(url,method)=>{
    assert.equal(method,undefined)
    assert.equal(url,'/board?projectId=2')
    return {...board,projects,projectId:modern?2:1}
  },v=>{view=v},browser)
  await panel.refresh()
  assert.equal(view.offline,false)
  assert.equal(view.serverProject,1)
  assert.equal(view.board,undefined)
  assert.equal(await panel.change(path,edit,1),false)
  assert.equal(await panel.change(path,edit,2),false)
  modern=true
  await panel.refresh()
  assert.equal(view.board.projectId,2)
  assert.equal(view.serverProject,null)
  assert.equal(view.unavailable,false)
})

test('an old save cannot redirect the current tab or change its saving state',async()=>{
  const browser=tab()
  let view, finishOld, finishNew
  const panel=createPanel(async(url,method,input)=>{
    if(method) return new Promise(resolve=>{
      if(input.projectId===1)finishOld=resolve
      else finishNew=resolve
    })
    return {...board,projectId:projectFromUrl(new URL(url,home)) ?? 1}
  },v=>{view=v},browser)
  await panel.refresh()
  const old=panel.change('/project',{name:'A new project'},1)
  await panel.open(2)
  const current=panel.change('/ideas',{text:'Only on Two'},2)
  finishOld({projectId:3})
  assert.equal(await old,false)
  assert.equal(view.changing,true)
  assert.equal(view.board.projectId,2)
  assert.equal(browser.location.href,projectUrl(2,home))
  finishNew()
  assert.equal(await current,true)
  assert.equal(view.changing,false)
})

test('project creation, restore and deletion follow only the returned destination',async()=>{
  const browser=tab()
  let view
  const panel=createPanel(async(url,method,input)=>{
    if(method)return {projectId:input.action==='delete'?1:2}
    return {...board,projectId:projectFromUrl(new URL(url,home)) ?? 1}
  },v=>{view=v},browser)
  await panel.refresh()
  for (const [url,fields,from,to] of [['/project',{name:'New'},1,2],['/project/manage',{action:'delete'},2,1],['/project/manage',{action:'restore'},1,2]]){
    assert.equal(await panel.change(url,fields,from),true)
    assert.equal(view.board.projectId,to)
    assert.equal(browser.location.href,projectUrl(to,home))
  }
  assert.equal(browser.entries.length,3)
  assert.deepEqual(browser.entries.map(projectFromUrl),[1,1,2])
})
