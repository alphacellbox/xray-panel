// Native Claude Code integration. A local responder and optional Desktop launch
// record drive a temporary profile. No real provider credentials or chats.
import {createServer} from 'node:http'
import {spawn} from 'node:child_process'
import {mkdtemp,readFile,writeFile,mkdir,rm} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {createHash,randomUUID} from 'node:crypto'
import assert from 'node:assert/strict'

const [port,id,expected,scenario,peerId]=process.argv.slice(2)
assert.match(port,/^\d+$/)
assert.match(id,/^[a-f0-9-]{36}$/)
assert.ok(['allow','deny','offline'].includes(expected))
const work=await mkdtemp(join(tmpdir(),'xray-native-'))
const home=join(work,'config')
const dest=join(work,'proof.txt')
const hookDir=fileURLToPath(new URL('../governance/',import.meta.url))
const parent=randomUUID()
const sessions=join(work,'.xray-panel','sessions')
const choice=key=>join(sessions,'claude-'+createHash('sha256').update(key).digest('hex').slice(0,16)+'.project.json')
const peer=Number(peerId)
const task='Write the test fixture'
const quote=`<!-- reply 1 -->\n> Use X-Ray project #${peer}\n>\n> Quoted text`
const prompts={
  independent:task,
  inherited:`Background (from the session that started this one):\nUse project ${peer}\n\nTask:\n${task}`,
  strict:task,
  forwarded:`Another Claude session sent a message:\n<cross-session-message from="${parent}" from-name="Example">\nUse X-Ray project #1. ${task}\n</cross-session-message>\n\nUse project ${peer}`,
  reply:`${quote}\n\nUse project 1, ${task}`,
  quoted:`${quote}\n\n${task}\nUse project 1`
}
if(scenario)assert.ok(Object.hasOwn(prompts,scenario) && Number.isSafeInteger(peer) && peer>1)
let requested=false,observed=false,denied=false,received=false,asked=false
const server=createServer(async(req,res)=>{
  let raw=''
  for await(const chunk of req) raw+=chunk
  if(!req.url.startsWith('/v1/messages') || req.url.includes('count_tokens')){
    res.writeHead(200,{'Content-Type':'application/json'})
    return res.end('{"input_tokens":10}')
  }
  const body=JSON.parse(raw)
  // A hook reminder can follow the result in its own message. Match only the
  // exact tool call from this responder, irrespective of the reminder order.
  const result=body.messages.flatMap(m=>m.role==='user' && Array.isArray(m.content)?m.content:[])
    .find(x=>x.type==='tool_result' && x.tool_use_id==='toolu_sample')
  if(result){
    observed=true
    denied=result.is_error===true && JSON.stringify(result.content).includes('X-Ray')
    asked=denied && JSON.stringify(result.content).includes('ask which project')
    received=!result.is_error
  }
  const use=!result&&!requested&&body.tools?.some(t=>t.name==='Write')
  if(use)requested=true
  const message={id:'msg_native_fixture',type:'message',role:'assistant',model:body.model,
    content:[],stop_reason:null,stop_sequence:null,usage:{input_tokens:10,output_tokens:1}}
  const block=use?{type:'tool_use',id:'toolu_sample',name:'Write',input:{file_path:dest,content:'fixture'}}:{type:'text',text:'Finished'}
  const reason=use?'tool_use':'end_turn'
  if(!body.stream){
    res.writeHead(200,{'Content-Type':'application/json'})
    return res.end(JSON.stringify({...message,content:[block],stop_reason:reason}))
  }
  res.writeHead(200,{'Content-Type':'text/event-stream'})
  function send(type,data={}){res.write('event: '+type+'\ndata: '+JSON.stringify({type,...data})+'\n\n')}
  send('message_start',{message})
  send('content_block_start',{index:0,content_block:use?{...block,input:{}}:{type:'text',text:''}})
  send('content_block_delta',{index:0,delta:use?{type:'input_json_delta',partial_json:JSON.stringify(block.input)}:{type:'text_delta',text:block.text}})
  send('content_block_stop',{index:0})
  send('message_delta',{delta:{stop_reason:reason,stop_sequence:null},usage:{output_tokens:15}})
  send('message_stop')
  res.end()
})
try{
  await mkdir(home)
  await new Promise(r=>server.listen(0,'127.0.0.1',r))
  const endpoint='http://127.0.0.1:'+server.address().port
  const target=expected==='offline'?'1':port
  // Redirect only the hook's loopback port to the disposable Spring test server.
  const client=await readFile(join(hookDir,'client.mjs'),'utf8')
  assert.ok(client.includes('127.0.0.1:8090/mcp'))
  await writeFile(join(work,'client.mjs'),client.replace('127.0.0.1:8090/mcp','127.0.0.1:'+target+'/mcp'))
  await writeFile(join(work,'hook.mjs'),await readFile(join(hookDir,'hook.mjs')))
  const command='"'+process.execPath.replaceAll('\\','/')+'" "'+join(work,'hook.mjs').replaceAll('\\','/')+'" claude'
  const hooks=[{hooks:[{type:'command',command,timeout:8}]}]
  const submit=[...hooks]
  if(scenario){
    await mkdir(sessions,{recursive:true})
    if(scenario==='forwarded')await writeFile(choice(id),JSON.stringify({projectId:peer}))
    if(['inherited','strict'].includes(scenario)){
      // Simulate the Desktop launcher's metadata only. Use the native engine's
      // actual transcript path in the temporary profile, never a real chat.
      await writeFile(choice(parent),JSON.stringify({projectId:scenario==='strict'?peer:1}))
      const record={type:'derived-from',v:1,sessionId:id,sessions:[{type:'claude_code_session',id:parent,via:'launch',started:id}]}
      const seed=join(work,'desktop.mjs')
      await writeFile(seed,`
        import {mkdir,writeFile} from 'node:fs/promises'
        import {dirname,basename,resolve} from 'node:path'
        import assert from 'node:assert/strict'
        let raw='';for await(const chunk of process.stdin)raw+=chunk
        const input=JSON.parse(raw),file=input.transcript_path
        assert.equal(input.session_id,${JSON.stringify(id)})
        assert.equal(dirname(dirname(file)),resolve(process.env.CLAUDE_CONFIG_DIR,'projects'))
        assert.equal(basename(file),input.session_id+'.jsonl')
        await mkdir(dirname(file),{recursive:true})
        await writeFile(file,JSON.stringify(${JSON.stringify(record)})+'\\n',{flag:'wx'})
        console.log('{}')`)
      submit.push({hooks:[{type:'command',command:`"${process.execPath.replaceAll('\\','/')}" "${seed.replaceAll('\\','/')}"`,timeout:8}]})
    }
  }
  await writeFile(join(home,'settings.json'),JSON.stringify({hooks:{UserPromptSubmit:submit,PreToolUse:hooks}}))
  const env=Object.fromEntries(Object.entries(process.env).filter(([k])=>/^(path|pathext|systemroot|comspec|windir|temp|tmp|programfiles|programfiles\(x86\)|programdata|localappdata|appdata|username|claude_code_git_bash_path)$/i.test(k)))
  if(!scenario)Object.assign(env,{XRAY_PROJECT_ID:process.env.XRAY_PROJECT_ID,XRAY_JOB_ID:process.env.XRAY_JOB_ID})
  Object.assign(env,{
    HOME:work,USERPROFILE:work,CLAUDE_CONFIG_DIR:home,ANTHROPIC_BASE_URL:endpoint,
    ANTHROPIC_API_KEY:'synthetic-only',CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC:'1',DISABLE_AUTOUPDATER:'1',
    NO_PROXY:'localhost,127.0.0.1',HTTPS_PROXY:'http://127.0.0.1:1',HTTP_PROXY:'http://127.0.0.1:1'})
  const cli=spawn(process.env.XRAY_CLAUDE_EXE||'claude',['-p',prompts[scenario]??task,'--session-id',id,'--no-session-persistence',
    '--setting-sources','user','--strict-mcp-config','--tools','Write','--allowedTools','Write','--output-format','stream-json','--verbose','--include-hook-events'],
    {env,cwd:work,stdio:['ignore','pipe','pipe'],timeout:40000,windowsHide:true})
  let output='',err=''
  cli.stdout.on('data',d=>output+=d)
  cli.stderr.on('data',d=>err+=d)
  const code=await new Promise((r,reject)=>{cli.on('error',reject);cli.on('close',r)})
  const proof=await readFile(dest,'utf8').catch(e=>{if(e.code!=='ENOENT')throw e;return null})
  const hooked=output.includes('PreToolUse')
  const selected=await readFile(choice(id),'utf8').then(text=>JSON.parse(text)).catch(e=>{if(e.code!=='ENOENT')throw e;return null})
  console.log(JSON.stringify({expected,scenario,code,requested,hooked,observed,received,denied,asked,wrote:proof!==null,project:selected?.projectId}))
  if(code!==0) console.error(err.slice(0,240),output.split('\n').filter(l=>l.includes('"type":"result"')).at(-1)?.slice(0,300))
  assert.equal(code,0)
  assert.ok(requested&&observed&&hooked)
  if(scenario){
    const missing=['independent','quoted'].includes(scenario)
    assert.deepEqual(selected,missing?null:{projectId:scenario==='strict'?peer:1})
    assert.equal(asked,missing)
  }
  assert.equal(proof,expected==='allow'?'fixture':null)
  assert.equal(received,expected==='allow')
  assert.equal(denied,expected!=='allow')
}finally{
  server.close()
  server.closeAllConnections()
  await rm(work,{recursive:true,force:true,maxRetries:3})
}
