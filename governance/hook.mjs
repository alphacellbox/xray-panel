import { chooseProject, inspect } from './client.mjs'
import { pathToFileURL } from 'node:url'
import { open, realpath } from 'node:fs/promises'
import { homedir } from 'node:os'
import { basename, dirname, isAbsolute, join, resolve } from 'node:path'

// Desktop wraps peer messages with a sender tag and appends its own footer.
// Only consider the start of the body or launch task, never the background.
function claudeBody(prompt) {
  if(typeof prompt!=='string')return
  let text=prompt.trim().replaceAll('\r\n','\n')
  const peer=text.match(/^Another Claude session sent a message:[ \t]*\n+<cross-session-message(?:[ \t]+[\w:-]+="[^"\n]*")*[ \t]*>/)
  if(peer){
    const end=text.indexOf('</cross-session-message>',peer[0].length)
    if(end<0)return
    text=text.slice(peer[0].length,end).trim()
  }else{
    const launch=text.match(/^(?:<system-reminder>[\s\S]*?<\/system-reminder>\s*)?Background \(from the session that started this one\):[ \t]*\n/)
    if(launch){
      const task=text.indexOf('\n\nTask:',launch[0].length)
      if(task<0)return
      text=text.slice(task+'\n\nTask:'.length).trimStart()
    }
  }
  // Desktop prefixes a reply with a numbered marker and one or more quoted
  // lines. Stop at the very first non-quote block, including pasted content.
  if(!text.startsWith('<!-- reply '))return text
  const lines=text.split('\n')
  let i=0
  while(/^<!-- reply [1-9]\d* -->[ \t]*$/.test(lines[i])){
    i++
    if(!lines[i]?.startsWith('>'))return
    while(lines[i]?.startsWith('>'))i++
    while(i<lines.length && !lines[i].trim())i++
  }
  return lines.slice(i).join('\n')
}

const sessionId=/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i
// The Desktop engine records launch ancestry before the first message. The
// transcript can first appear at PreToolUse, so a missing file is retryable.
async function launchParent({session_id:id,transcript_path:file},config=process.env.CLAUDE_CONFIG_DIR||join(homedir(),'.claude')){
  if(!sessionId.test(id) || typeof file!=='string' || !isAbsolute(file))return
  const root=resolve(config,'projects')
  if(basename(file)!==id+'.jsonl' || dirname(dirname(resolve(file)))!==root)return
  try {
    const path=await realpath(file)
    if(basename(path)!==id+'.jsonl' || dirname(dirname(path))!==await realpath(root))return
    const fd=await open(path,'r')
    const buffer=Buffer.alloc(4096)
    try {
      if(!(await fd.stat()).isFile())return
      const {bytesRead}=await fd.read(buffer,0,buffer.length,0)
      const end=buffer.subarray(0,bytesRead).indexOf(10)
      if(end<0)return
      const row=JSON.parse(buffer.toString('utf8',0,end))
      if(row.type!=='derived-from' || row.v!==1 || row.sessionId!==id || !Array.isArray(row.sessions))return
      const links=row.sessions.filter(link=>link?.type==='claude_code_session' && link.via==='launch' && link.started===id)
      if(links.length===1 && sessionId.test(links[0].id) && links[0].id!==id)return links[0].id
    } finally {await fd.close()}
  } catch { /* No usable launch record. Keep normal new-chat behavior. */ }
}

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
    const target=projectTarget(harness==='claude'?claudeBody(input.prompt):input.prompt)
    if(target!==undefined)await chooseProject(harness,input.session_id,target,options)
  }
  const {context,allowed}=await inspect(harness,input.session_id,pre?(input.tool_name||'unknown'):null,{
    projectId:process.env.XRAY_PROJECT_ID?Number(process.env.XRAY_PROJECT_ID):undefined,
    jobId:process.env.XRAY_JOB_ID?Number(process.env.XRAY_JOB_ID):undefined,track:pre,...options,
    launchParent:harness==='claude'?()=>launchParent(input,options?.claudeDir):undefined})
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
