import { inspect, followUpTool, classify } from './client.mjs'
import { AsyncLocalStorage } from 'node:async_hooks'

// The scope lives only for the nested host call. No chat or project selection is stored.
const calls=new AsyncLocalStorage()
export function jobAction(check=inspect) {
  return {
    name:'xray_action',options:{codemode:false},
    description:'Run one tool for an approved X-Ray job. Supply the original tool name and input. Uses normal host permissions.',
    input:{type:'object',additionalProperties:false,required:['projectId','jobId','tool','input'],properties:{
      projectId:{type:'integer',minimum:1},jobId:{type:'integer',minimum:1},tool:{type:'string',minLength:1},
      input:{type:'object',additionalProperties:true}
    }},
    async execute({projectId,jobId,tool,input},ctx) {
      if(!Number.isSafeInteger(projectId)||!Number.isSafeInteger(jobId)||tool==='xray_action'||ctx.automation)
        throw Error('Expected an explicit project, job and tool')
      const scope={projectId,jobId}
      const result=await check('opencode',ctx.sessionID,tool,{...scope,track:true})
      if(!result.allowed)throw Error(result.context)
      const {runPromise}=await import('effect/Effect')
      let nested
      try {
        nested=await calls.run(scope,()=>runPromise(ctx.tool.call(tool,input),{signal:ctx.signal}))
      } catch (error) {
        if(!ctx.signal?.aborted)await result.failure?.()
        throw error
      }
      const exit=nested.metadata?.exit ?? nested.output?.code
      if(nested.isError===true || (Number.isInteger(exit) && exit!==0))await result.failure?.()
      // Only the nested tool declares the schema for its structured output.
      return {content:nested.content??JSON.stringify(nested.output??null),metadata:nested.metadata}
    }
  }
}

export function connector(check=inspect) {
  return {
    id:'local.xray-governance',
    async setup(ctx) {
      let recovery
      // Notification routing is independent of execution.
      if(ctx.tool.transform) {
        const tool=followUpTool()
        await ctx.tool.transform(editor=>{editor.add(tool);editor.add(jobAction(check))})
        recovery=tool.name
      }
      await ctx.session.hook('context',async e=>{
        if(!e.sessionID) return
        const r=await check('opencode',e.sessionID,null)
        if(r.context) e.system.push({type:'text',text:r.context})
      })
      await ctx.permission.hook('evaluate',async e=>{
        if(!e.sessionID || e.effect==='deny')return
        if(recovery && (e.action===recovery || e.action==='xray_action'))return
        const r=await check('opencode',e.sessionID,e.action,calls.getStore())
        if(!r.allowed){ e.effect='deny'; e.message=r.context }
      })
      await ctx.tool.hook('execute.before',async e=>{
        if(recovery && (e.tool===recovery || e.tool==='xray_action'))return
        const scope=calls.getStore()
        if(!scope && ['edit','command','delegate'].includes(classify(e.tool)))
          throw Error('Use xray_action with projectId and jobId for this tool.')
        const r=await check('opencode',e.sessionID,e.tool,scope)
        if(!r.allowed) throw new Error(r.context)
      })
    }
  }
}
export default connector()
