import assert from 'node:assert/strict'
import { test } from 'node:test'
import { request } from 'node:http'
import { dashboard, listen, wifiNetwork } from '../frontend/dashboard.mjs'

const loopback = '127.0.0.1'
const files = new Map([['/index.html', '<div id="root"></div>'], ['/assets/app.js', '/* built */']])

test('dual-stack dashboard accepts mapped IPv4 and IPv6 literals with matching hosts only', async t => {
  const server = await listen(dashboard(files), '::', 0)
  t.after(() => server.close())
  const {port} = server.address()
  for (const host of ['127.0.0.1', '[::1]', 'localhost']) {
    const response = await fetch(`http://${host}:${port}/`)
    assert.equal(response.status, 200)
    await response.text()
  }
})

async function fixture(t) {
  const requests = []
  const backend = await listen(async (req, res) => {
    let body = ''
    for await (const chunk of req) body += chunk
    requests.push({ path: req.url, headers: req.headers, body })
    if (req.url.includes('since=')) return res.writeHead(204).end()
    if (req.url.endsWith('/action')) return res.writeHead(409).end()
    res.writeHead(200, { 'Content-Type': 'application/json', 'Set-Cookie': 'example=fixture' })
    res.end(JSON.stringify({ projectId: 4 }))
  }, loopback, 0)
  const server = await listen(dashboard(files, backend.address().port), loopback, 0)
  t.after(() => {
    for (const s of [server, backend]) {
      s.close()
      s.closeAllConnections()
    }
  })
  const origin = `http://${loopback}:${server.address().port}`
  const headers = { origin, 'Content-Type': 'application/json', 'X-Panel-Action': 'panel' }
  return { requests, origin, headers, backend }
}

test('the same built dashboard handles project links and browser reads on one origin', async t => {
  const { origin, requests } = await fixture(t)
  const page = await fetch(origin + '/?projectId=4')
  assert.equal(page.headers.get('x-xray-panel'), 'dashboard')
  assert.equal(await page.text(), files.get('/index.html'))
  assert.equal(await (await fetch(origin + '/assets/app.js')).text(), files.get('/assets/app.js'))
  const board = await fetch(origin + '/api/board?projectId=4')
  assert.deepEqual(await board.json(), { projectId: 4 })
  assert.equal(board.headers.get('cache-control'), 'no-store')
  assert.equal(board.headers.get('set-cookie'), null)
  assert.equal((await fetch(origin + '/api/board?projectId=4&since=17')).status, 204)
  assert.deepEqual(requests.map(r => r.path), ['/api/board?projectId=4', '/api/board?projectId=4&since=17'])
})

test('mobile saves, bodyless approvals and stale updates retain their project, body and result', async t => {
  const { origin, headers, requests } = await fixture(t)
  const body = JSON.stringify({ projectId: 4, title: 'Phone 📱', plan: 'Save on Wi-Fi' })
  const post = { method: 'POST', headers: { ...headers, Cookie: 'fixture=1', 'Mcp-Session-Id': 'fixture' } }
  assert.equal((await fetch(origin + '/api/backlog', { ...post, body })).status, 200)
  assert.equal((await fetch(origin + '/api/requests/9/approve?projectId=4', post)).status, 200)
  assert.equal((await fetch(origin + '/api/jobs/9/action', { ...post, body })).status, 409)
  assert.deepEqual(requests.map(r => [r.path, r.body]), [
    ['/api/backlog', body], ['/api/requests/9/approve?projectId=4', ''], ['/api/jobs/9/action', body],
  ])
  for (const r of requests) {
    assert.equal(r.headers.origin, 'http://localhost:5173')
    assert.equal(r.headers['x-panel-action'], 'panel')
    assert.equal(r.headers.cookie, undefined)
    assert.equal(r.headers['mcp-session-id'], undefined)
  }
})

test('only the built files and browser API are available', async t => {
  const { origin, requests } = await fixture(t)
  for (const path of ['/mcp','/src/main.jsx','/@vite/client','/.env.local','/wifi.local','/api/%2e%2e/mcp','/api/%2fmcp','/api//mcp','/api/board;other']) {
    assert.equal((await fetch(origin + path)).status, 404, path)
  }
  assert.equal((await fetch(origin + '/api/board', { method: 'PUT' })).status, 405)
  assert.equal(requests.length, 0)
})

test('foreign origins, unrelated hostnames and missing browser action headers are refused', async t => {
  const { origin, headers, requests } = await fixture(t)
  for (const values of [ { ...headers, origin:'https://example.invalid' }, { ...headers, origin:'null' },
    { 'Content-Type':'application/json', 'X-Panel-Action':'panel' }, { origin, 'Content-Type':'application/json' } ]) {
    assert.equal((await fetch(origin + '/api/project', { method: 'POST', headers:values, body:'{}' })).status, 403)
  }
  const status = await new Promise((resolve, reject) => {
    request(origin + '/api/board', { headers:{ Host:'example.invalid' } }, r => {
      r.resume()
      resolve(r.statusCode)
    }).on('error', reject).end()
  })
  assert.equal(status, 403)
  assert.equal(requests.length, 0)
})

test('when the backend stops, the dashboard stays available and reads report failure', async t => {
  const { origin, backend } = await fixture(t)
  await new Promise(resolve => backend.close(resolve))
  assert.equal((await fetch(origin + '/api/board')).status, 502)
  assert.equal((await fetch(origin + '/')).status, 200)
})

test('Wi-Fi address discovery follows DHCP only on the selected adapter and subnet', () => {
  const wifi = wifiNetwork({ interface:'Wi-Fi', subnet:'192.168.50.0/24' })
  const adapter = address => [{ address, cidr:address+'/24', family:'IPv4', internal:false }]
  assert.equal(wifi.address({ VPN:adapter('192.168.50.4') }), undefined)
  assert.equal(wifi.address({ 'Wi-Fi':adapter('192.168.60.8') }), undefined)
  for (const address of ['192.168.50.4','192.168.50.79']) {
    assert.equal(wifi.address({ 'Wi-Fi':adapter(address) }), address)
    assert(wifi.includes(address))
  }
  assert(!wifi.includes('192.168.51.4'))
  assert(!wifi.includes('127.0.0.1'))
  for (const subnet of ['0.0.0.0/0','192.168.0.0/8','200.0.0.0/24','10.0.0.0/99']) {
    assert.throws(() => wifiNetwork({ interface:'Wi-Fi', subnet }))
  }
})
