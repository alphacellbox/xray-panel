// Run only from the disposable browser suite. Redirect just the local MCP transport.
import { handle } from '../governance/hook.mjs'
import assert from 'node:assert/strict'
const [, ,port,dir]=process.argv
assert(Number(port)>1024 && !['8090','5173'].includes(port))
const original=globalThis.fetch
globalThis.fetch=(url,options)=>{
  assert.equal(url,'http://127.0.0.1:8090/mcp')
  return original('http://127.0.0.1:'+Number(port)+'/mcp',options)
}
const result=await handle('codex',{session_id:'fixture-browser',hook_event_name:'PreToolUse',tool_name:'Bash'},{dir,projectId:1,jobId:Number(process.argv[4])})
console.log(JSON.stringify(result))
