// Native Claude Code integration. Only the responder is simulated. No real provider credentials.
import {createServer} from 'node:http'
import {spawn} from 'node:child_process'
import {mkdtemp,readFile,writeFile,mkdir,rm} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import assert from 'node:assert/strict'

const [port,id,expected]=process.argv.slice(2)
assert.match(port,/^\d+$/)
assert.match(id,/^[a-f0-9-]{36}$/)
assert.ok(['allow','deny','offline'].includes(expected))
const work=await mkdtemp(join(tmpdir(),'xray-native-'))
const home=join(work,'config')
const dest=join(work,'proof.txt')
const hookDir=fileURLToPath(new URL('../governance/',import.meta.url))
let requested=false,observed=false,denied=false,received=false
const server=createServer(async(req,res)=>{
  let raw=''
  for await(const chunk of req) raw+=chunk
  if(!req.url.startsWith('/v1/messages') || req.url.includes('count_tokens')){
    res.writeHead(200,{'Content-Type':'application/json'})
    return res.end('{"input_tokens":10}')
  }
  const body=JSON.parse(raw)
  const last=body.messages.at(-1)
  const result=Array.isArray(last.content)&&last.content.find(x=>x.type==='tool_result')
  if(result){
    observed=true
    denied=result.is_error===true && JSON.stringify(result.content).includes('X-Ray')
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
  await writeFile(join(home,'settings.json'),JSON.stringify({hooks:{UserPromptSubmit:hooks,PreToolUse:hooks}}))
  const env=Object.fromEntries(Object.entries(process.env).filter(([k])=>/^(path|pathext|systemroot|comspec|windir|temp|tmp|programfiles|programfiles\(x86\)|programdata|localappdata|appdata|username|claude_code_git_bash_path)$/i.test(k)))
  Object.assign(env,{XRAY_PROJECT_ID:process.env.XRAY_PROJECT_ID,XRAY_JOB_ID:process.env.XRAY_JOB_ID,
    HOME:work,USERPROFILE:work,CLAUDE_CONFIG_DIR:home,ANTHROPIC_BASE_URL:endpoint,
    ANTHROPIC_API_KEY:'synthetic-only',CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC:'1',DISABLE_AUTOUPDATER:'1',
    NO_PROXY:'localhost,127.0.0.1',HTTPS_PROXY:'http://127.0.0.1:1',HTTP_PROXY:'http://127.0.0.1:1'})
  const cli=spawn(process.env.XRAY_CLAUDE_EXE||'claude',['-p','Write the test fixture','--session-id',id,'--no-session-persistence',
    '--setting-sources','user','--strict-mcp-config','--tools','Write','--allowedTools','Write','--output-format','stream-json','--verbose','--include-hook-events'],
    {env,cwd:work,stdio:['ignore','pipe','pipe'],timeout:40000,windowsHide:true})
  let output='',err=''
  cli.stdout.on('data',d=>output+=d)
  cli.stderr.on('data',d=>err+=d)
  const code=await new Promise((r,reject)=>{cli.on('error',reject);cli.on('close',r)})
  const proof=await readFile(dest,'utf8').catch(e=>{if(e.code!=='ENOENT')throw e;return null})
  const hooked=output.includes('PreToolUse')
  console.log(JSON.stringify({expected,code,requested,hooked,observed,received,denied,wrote:proof!==null}))
  if(code!==0) console.error(err.slice(0,240),output.split('\n').filter(l=>l.includes('"type":"result"')).at(-1)?.slice(0,300))
  assert.equal(code,0)
  assert.ok(requested&&observed&&hooked)
  assert.equal(proof,expected==='allow'?'fixture':null)
  assert.equal(received,expected==='allow')
  assert.equal(denied,expected!=='allow')
}finally{
  server.close()
  server.closeAllConnections()
  await rm(work,{recursive:true,force:true,maxRetries:3})
}
