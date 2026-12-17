import test from 'node:test'
import assert from 'node:assert/strict'
import gate from './index.mjs'

async function host(ask) {
  const hooks = {}
  const hook = (name, fn) => { hooks[name] = fn }
  await gate.setup({session:{hook}, tool:{hook}, permission:{hook, assert:ask}})
  return {
    run:(tool,sessionID='one') => hooks['execute.before']({tool, sessionID}),
    reset:()=>hooks.prompt({sessionID:'one'}),
    evaluate:hooks.evaluate
  }
}

test('reads can plan; parallel actions wait together; sessions and prompts are separate', async () => {
  let count = 0
  const wait = Promise.withResolvers()
  const h = await host(() => { count++; return wait.promise })
  await h.run('read')
  assert.equal(count,0)
  let ran = false
  const work = Promise.all([h.run('shell'),h.run('patch')]).then(()=>{ran=true})
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(ran,false)
  assert.equal(count,1)
  wait.resolve()
  await work
  await h.run('execute','two')
  h.reset()
  await h.run('subagent')
  assert.equal(count,3)
})

test('rejection blocks retries, explicit deny preserved and saved allows prompt again', async () => {
  let calls=0
  const h=await host(()=>{calls++;throw new Error('declined')})
  await assert.rejects(h.run('shell'),/declined/)
  await assert.rejects(h.run('execute'),/declined/)
  assert.equal(calls,1)
  for(const effect of ['allow','deny']) {
    const e={action:'xray.plan',effect}
    h.evaluate(e)
    assert.equal(e.effect,effect==='deny'?'deny':'ask')
  }
})

test('a late approval cannot release a superseded request', async () => {
  const wait=Promise.withResolvers()
  const h=await host(()=>wait.promise)
  const pending=h.run('edit')
  h.reset()
  wait.resolve()
  await assert.rejects(pending,/expired/)
})
