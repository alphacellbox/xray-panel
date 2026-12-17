import { inspect, watchPanel, followUpTool } from './client.mjs'
import { readFile } from 'node:fs/promises'

export function connector(check=inspect) {
  return {
    id:'local.xray-governance',
    async setup(ctx) {
      let watch, recovery
      try {
        const config=JSON.parse(await readFile(new URL('./watch.json',import.meta.url),'utf8'))
        watch=watchPanel(ctx,config)
        if(ctx.tool.transform) {
          const tool=followUpTool(config)
          await ctx.tool.transform(editor=>editor.add(tool))
          recovery=tool.name
        }
      } catch(e) {
        if(e.code!=='ENOENT')console.warn('Invalid X-Ray watch configuration')
      }
      await ctx.session.hook('context',async e=>{
        if(!e.sessionID) return
        void watch?.bind(e.sessionID)
        const r=await check('opencode',e.sessionID,null)
        if(r.context) e.system.push({type:'text',text:r.context})
      })
      await ctx.permission.hook('evaluate',async e=>{
        if(!e.sessionID || e.effect==='deny')return
        if(recovery && e.action===recovery)return
        const r=await check('opencode',e.sessionID,e.action)
        if(!r.allowed){ e.effect='deny'; e.message=r.context }
      })
      await ctx.tool.hook('execute.before',async e=>{
        void watch?.bind(e.sessionID)
        if(recovery && e.tool===recovery)return
        const r=await check('opencode',e.sessionID,e.tool)
        if(!r.allowed) throw new Error(r.context)
      })
      return ()=>watch?.close()
    }
  }
}
export default connector()
