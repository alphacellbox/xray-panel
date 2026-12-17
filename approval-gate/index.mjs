const planning = new Set(['read', 'glob', 'grep', 'question', 'skill'])
const action = 'xray.plan'

export default {
  id: 'local.xray-approval-gate',
  async setup(ctx) {
    // Share the decision between parallel calls, never between user prompts.
    const decisions = new Map()
    await ctx.session.hook('prompt', ({sessionID}) => {
      decisions.delete(sessionID)
    })
    await ctx.session.hook('context', ({system}) => {
      system.push({type:'text', text:
        'Before using action tools, present the plan in chat: goal, actions, affected resources and verification. ' +
        'OpenCode asks for approval of this request before the first action. If declined, stop. ' +
        'Approval does not authorize unrelated tasks or replace X-Ray panel approvals.'})
    })
    await ctx.permission.hook('evaluate', event => {
      if (event.action === action && event.effect !== 'deny') event.effect = 'ask'
    })
    await ctx.tool.hook('execute.before', async event => {
      if (planning.has(event.tool)) return
      const {sessionID, agent, messageID, id, tool} = event
      let decision = decisions.get(sessionID)
      if (!decision) {
        decision = Promise.resolve().then(() => ctx.permission.assert({
          sessionID, agent, action, save: [],
          resources: [`Approve the plan in chat for this request only (first tool: ${tool})`],
          source: {type:'tool', messageID, id}
        }))
        decisions.set(sessionID, decision)
      }
      await decision
      if (decisions.get(sessionID) !== decision) throw new Error('Plan changed; approval expired.')
    })
  }
}
