import { inspect } from './client.mjs'
import { pathToFileURL } from 'node:url'

export async function handle(harness,input,options) {
  const event=input.hook_event_name
  if(!['UserPromptSubmit','PreToolUse','SessionStart'].includes(event)) return {}
  const pre=event==='PreToolUse'
  const {context,allowed}=await inspect(harness,input.session_id,pre?(input.tool_name||'unknown'):null,options)
  if(pre && !allowed) return {hookSpecificOutput:{
    hookEventName:event, permissionDecision:'deny',permissionDecisionReason:context
  }}
  if(!context) return {}
  const output={hookSpecificOutput:{hookEventName:event,additionalContext:context}}
  if(harness==='codex' && context.includes(' notices: ')) {
    output.systemMessage=context.split('\n').findLast(line=>line.includes(' notices: '))
  }
  return output
}
if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href) {
  try {
    let raw=''
    process.stdin.setEncoding('utf8')
    for await(const chunk of process.stdin) raw+=chunk
    console.log(JSON.stringify(await handle(process.argv[2],JSON.parse(raw))))
  } catch {
    console.log(JSON.stringify({decision:'block',reason:'Could not check X-Ray policy.'}))
  }
}
