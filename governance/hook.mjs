import { chooseProject, inspect } from './client.mjs'
import { pathToFileURL } from 'node:url'

// undefined leaves this chat alone; null rejects a malformed switch, including
// when the chat previously had a valid selection. Never search inside a reply.
function projectTarget(prompt) {
  if(typeof prompt!=='string')return
  const text=prompt.trim()
  const full=text.match(/^(?:use|switch[ \t]+to)[ \t]+x-?ray[ \t]+project(?=\s|[.,;:!?#"]|$)/i)
  // A missing target is a failed switch. Ordinary instructions such as
  // "Use project files" do not try to change the selection.
  const command=full??text.match(/^use[ \t]+project(?=\s*(?:[+-]?\d|[.,;:!?#"]|$))/i)
  if(!command)return
  const suffix=text.slice(command[0].length)
  if(!/^\s/.test(suffix))return null
  const rest=suffix.trimStart()
  const token=rest.match(full?/^(?:#(\d+)|"([^"\r\n]+)")/:/^#?(\d+)/)
  if(!token){
    // Preserve standalone unquoted names. A broken ID or quote is never a name.
    if(!full || /^[#"]|[\r\n]/.test(rest))return null
    return rest.replace(/(?: for this session)?[.!]?$/i,'').trim()||null
  }
  const tail=rest.slice(token[0].length).replace(/^[ \t]+for this session\b/i,'')
  if(tail){
    const separator=tail.match(/^(?:[ \t]*(?:[.!](?=\s|$)|[,;:](?!\d)|\r?\n)|[ \t]+and\b)\s*/i)
    if(!separator)return null
    let task=tail.slice(separator[0].length)
    // A new line can start a numbered task or Markdown heading. Keep bare
    // numbers and IDs intact so a second selection is still rejected.
    if(separator[0].includes('\n'))task=task.replace(/^(?:\d+[.)]|#{1,6})[ \t]+(?=[^\s#\d])/,'')
    // Reject an immediate second choice, with or without another command verb.
    // Later mentions in the task (e.g. "review job #5") do not switch projects.
    const next=task.replace(/^(?:and\s+)?(?:then\s+)?(?:also\s+)?(?:please\s+)?/i,'')
    if(/^or\b/i.test(next) || /^(?:(?:use|switch to)\s+)?(?:x-?ray\s+project\b|(?:project\s+)?[#"\d])/i.test(next))return null
  }
  if(token[2])return token[2].trim()||null
  const id=Number(token[1])
  return Number.isSafeInteger(id) && id>0?id:null
}

export async function handle(harness,input,options) {
  const event=input.hook_event_name
  if(!['UserPromptSubmit','PreToolUse','SessionStart'].includes(event)) return {}
  const pre=event==='PreToolUse'
  if(event==='UserPromptSubmit') {
    const target=projectTarget(input.prompt)
    if(target!==undefined)await chooseProject(harness,input.session_id,target,options)
  }
  const {context,allowed}=await inspect(harness,input.session_id,pre?(input.tool_name||'unknown'):null,{
    projectId:process.env.XRAY_PROJECT_ID?Number(process.env.XRAY_PROJECT_ID):undefined,
    jobId:process.env.XRAY_JOB_ID?Number(process.env.XRAY_JOB_ID):undefined,track:pre,...options})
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
