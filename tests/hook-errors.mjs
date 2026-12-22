// Real hook transport, isolated Spring server and an unused loopback port.
import assert from 'node:assert/strict'
import {createServer} from 'node:net'
import {mkdtemp,rm} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {chooseProject,inspect} from '../governance/client.mjs'
import {handle} from '../governance/hook.mjs'

const [port,active,paused]=process.argv.slice(2).map(Number)
assert.ok(Number.isInteger(port) && port>1024 && port!==8090 && port!==5173)
assert.ok([active,paused].every(n=>Number.isSafeInteger(n) && n>0))
const dir=await mkdtemp(join(tmpdir(),'xray-errors-'))
const original=globalThis.fetch
const socket=createServer()
await new Promise(resolve=>socket.listen(0,'127.0.0.1',resolve))
const unused=socket.address().port
await new Promise(resolve=>socket.close(resolve))
let target=port
globalThis.fetch=(url,opts)=>{
  assert.equal(url,'http://127.0.0.1:8090/mcp')
  return original(`http://127.0.0.1:${target}/mcp`,opts)
}
try {
  const id='errors'
  const pre=async(projectId,jobId)=>{
    const input={hook_event_name:'PreToolUse',tool_name:'Bash',session_id:id,tool_input:{command:'private'}}
    const {hookSpecificOutput:x}=await handle('claude',input,{dir,projectId,jobId})
    assert.equal(x.permissionDecision,'deny')
    assert.doesNotMatch(x.permissionDecisionReason,/127\.0\.0\.1|ECONN|private|fetch failed|TypeError|http:/i)
    return x.permissionDecisionReason
  }
  assert.equal((await inspect('claude',id,'Bash',{dir,projectId:1,jobId:active})).allowed,true)
  const stopped=await pre(1,paused)
  const invalid=await pre(1,999999999)
  const wrongProject=await pre(999999999,active)
  const incomplete=await pre(1,undefined)
  target=unused
  const refused=await pre(1,active)
  await chooseProject('claude',id,1,{dir})
  const selection=await pre(undefined,undefined)
  console.log(JSON.stringify({stopped,invalid,wrongProject,incomplete,refused,selection}))
  assert.match(stopped,/not approved/)
  for(const why of [invalid,wrongProject,incomplete])assert.match(why,/invalid|both projectId and jobId/i)
  for(const why of [refused,selection])assert.match(why,/cannot reach/i)
  target=port
  await chooseProject('claude',id,1,{dir})
  assert.equal((await inspect('claude',id,'Bash',{dir,projectId:1,jobId:active})).allowed,true)
} finally {
  globalThis.fetch=original
  await rm(dir,{recursive:true,force:true})
}
