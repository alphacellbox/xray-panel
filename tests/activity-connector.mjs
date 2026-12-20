// The Java fixture supplies an isolated Spring server and disposable jobs. No host tools run.
import assert from 'node:assert/strict'
import {mkdtemp,rm,readFile,readdir} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {jobAction} from '../governance/opencode.mjs'
import {chooseProject,inspect,followUpTool} from '../governance/client.mjs'
import {randomUUID} from 'node:crypto'
import {succeed} from '../governance/node_modules/effect/dist/Effect.js'

const [port,one,two,paused]=process.argv.slice(2).map(Number)
assert.ok(Number.isInteger(port) && port>1024 && port!==8090 && port!==5173)
assert.ok([one,two,paused].every(n=>Number.isSafeInteger(n) && n>0))
const dir=await mkdtemp(join(tmpdir(),'xray-activity-'))
const fetchLocal=globalThis.fetch
let sessions=0
let lastSession
const sent=[]
globalThis.fetch=async(url,options)=>{
  assert.equal(url,'http://127.0.0.1:8090/mcp')
  const req=JSON.parse(options.body)
  if(req.method==='initialize')sessions++
  if(req.params.name==='report_job_activity'){
    assert.ok(options.headers['Mcp-Session-Id'])
    lastSession=options.headers['Mcp-Session-Id']
    sent.push(req.params.arguments)
  }
  return fetchLocal(`http://127.0.0.1:${port}/mcp`,options)
}
try {
  let invocations=0
  const action=jobAction((h,id,tool,scope)=>inspect(h,id,tool,{dir,...scope}))
  const write=(sessionID,jobId,exit)=>action.execute({projectId:1,jobId,tool:'shell',input:{command:'sensitive fixture'}},{sessionID,
    tool:{call:()=>{invocations++;return succeed({content:'sensitive output',metadata:{exit}})}}})
  const first='sensitive chat 1',second='sensitive chat 2'
  await chooseProject('opencode',first,1,{dir})
  await chooseProject('opencode',second,1,{dir})
  await assert.rejects(write(first,paused,0),/not approved/)
  assert.equal(sessions,0)
  await write(first,one,1)
  assert.equal(sessions,1)
  assert.equal(sent.length,2)
  assert.equal(sent[1].kind,'toolFailure')
  assert.ok(sent[1].revision>sent[0].revision)
  // Simulate the expired session a connector encounters after a panel restart.
  const expired=lastSession
  assert.equal((await fetchLocal(`http://127.0.0.1:${port}/mcp`,{method:'DELETE',headers:{'Mcp-Session-Id':expired}})).status,204)
  await write(first,one,0)
  assert.equal(sessions,2)
  assert.ok(lastSession!==expired)
  const reconnected=lastSession
  assert.deepEqual(sent[2],sent[3])
  await write(first,one,0)
  assert.equal(sent.length,4)
  await write(second,two,0)
  assert.equal(sessions,3)
  assert.equal(sent.length,5)
  assert.equal(invocations,4)
  const response=await fetchLocal(`http://127.0.0.1:${port}/mcp`,{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({jsonrpc:'2.0',id:5,method:'tools/call',params:{name:'get_job_activity',arguments:{projectId:1,id:one}}})})
  const {revision}=JSON.parse((await response.json()).result.content[0].text)
  const report={kind:'milestone',revision,eventId:randomUUID(),step:'Compare totals',next:'Inspect results',completed:'Read rows',evidence:'3/3 rows'}
  const receipt=await followUpTool({dir}).execute({action:'report',projectId:1,jobId:one,report},{sessionID:first})
  assert.equal(JSON.parse(receipt.content).status,'approved')
  assert.ok(lastSession===reconnected)
  assert.equal(sessions,3)
  assert.doesNotMatch(JSON.stringify(sent),/sensitive/)
  for(const [session,id] of [[first,one],[second,two]]){
    const result=await inspect('opencode',session,null,{dir})
    assert.match(result.context,new RegExp('project #1: #'+id+'\\.'))
    assert.doesNotMatch(result.context,/sensitive/)
  }
  for(const name of await readdir(dir))assert.doesNotMatch(await readFile(join(dir,name),'utf8'),/sensitive|Mcp-Session-Id/)
  console.log('Isolated connector: two chats, one reconnect, four check-ins, one milestone, one denial and two context restores passed')
} finally {
  globalThis.fetch=fetchLocal
  await rm(dir,{recursive:true,force:true})
}
