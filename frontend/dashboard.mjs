import { createServer, request } from 'node:http'
import { BlockList, isIPv4 } from 'node:net'
import { networkInterfaces } from 'node:os'

// The dashboard is the only browser origin. Spring and its MCP endpoint stay
// on loopback. Never pass through cookies, forwarding headers or arbitrary URLs.
function validOrigin(req) {
  const { localPort } = req.socket
  // Dual-stack sockets report IPv4 clients using IPv4-mapped addresses.
  const localAddress = req.socket.localAddress.replace(/^::ffff:(?=\d+\.)/, '')
  const host = req.headers.host
  const address = localAddress.includes(':') ? `[${localAddress}]` : localAddress
  const local = localAddress === '::1' || localAddress === '127.0.0.1'
  if (host !== `${address}:${localPort}` && !(local && host === `localhost:${localPort}`)) return false
  return req.headers.origin === `http://${host}` || (!req.headers.origin && req.method !== 'POST')
}

function fail(res, status) {
  res.writeHead(status, { 'Cache-Control': 'no-store' }).end()
}

export function browserApi(req, res, port = 8090) {
  const path = req.url.split('?', 1)[0]
  if (!/^\/api\/[a-z0-9-]+(?:\/[a-z0-9-]+)*$/.test(path)) return fail(res, 404)
  if (!validOrigin(req)) return fail(res, 403)
  const headers = {}
  if (req.method === 'POST') {
    if (req.headers['x-panel-action'] !== 'panel' || req.headers['content-type']?.split(';')[0] !== 'application/json') {
      return fail(res, 403)
    }
    // Only after validating the requesting browser above, identify this
    // dashboard to the loopback-only browser API using its local origin.
    headers.Origin = 'http://localhost:5173'
    headers['X-Panel-Action'] = 'panel'
    headers['Content-Type'] = 'application/json'
  } else if (req.method !== 'GET') return fail(res, 405)

  const upstream = request({ host: '127.0.0.1', port, method: req.method, path: req.url, headers }, response => {
    res.writeHead(response.statusCode, {
      'Content-Type': response.headers['content-type'] || 'application/json',
      'Cache-Control': 'no-store',
    })
    response.on('error', () => res.destroy())
    response.pipe(res)
  })
  upstream.setTimeout(10000, () => upstream.destroy())
  upstream.on('error', () => res.headersSent ? res.destroy() : fail(res, 502))
  res.on('close', () => upstream.destroy())
  if (req.method === 'POST') req.pipe(upstream)
  else upstream.end()
}

const mime = { html: 'text/html; charset=utf-8', css: 'text/css', js: 'text/javascript', svg: 'image/svg+xml' }

// Serve the same in-memory production bundle on every address. No filesystem
// paths, Vite development endpoints or source directories are resolvable here.
export function dashboard(files, apiPort = 8090) {
  return (req, res) => {
    res.setHeader('X-Content-Type-Options', 'nosniff')
    res.setHeader('X-Frame-Options', 'DENY')
    res.setHeader('X-XRay-Panel', 'dashboard')
    if (req.url.startsWith('/api/')) return browserApi(req, res, apiPort)
    if (!validOrigin(req)) return fail(res, 403)
    if (req.method !== 'GET' && req.method !== 'HEAD') return fail(res, 405)
    const path = req.url.split('?', 1)[0]
    const name = path === '/' ? '/index.html' : path
    const type = mime[name.split('.').at(-1)]
    if (!files.has(name) || !type) return fail(res, 404)
    res.writeHead(200, { 'Content-Type': type, 'Cache-Control': 'no-store' })
    res.end(files.get(name))
  }
}

// Follow a DHCP renewal on the configured Wi-Fi subnet. Avoid binding to every
// adapter on a laptop that also has VPNs, virtual machines or wired networks.
export function wifiNetwork(config) {
  const [base, bits] = config.subnet.split('/')
  const privateRange = base.startsWith('10.') ? 8 : base.startsWith('192.168.') ? 16 :
    /^172\.(1[6-9]|2\d|3[01])\./.test(base) ? 12 : 33
  if (!config.interface || !isIPv4(base) || !/^\d+$/.test(bits) || +bits < privateRange || +bits > 30) {
    throw new Error('Expected a Wi-Fi interface and private IPv4 subnet in wifi.local')
  }
  const subnet = new BlockList()
  subnet.addSubnet(base, +bits)
  return {
    includes: address => isIPv4(address) && subnet.check(address),
    address(interfaces = networkInterfaces()) {
      return interfaces[config.interface]?.find(ip => !ip.internal && ip.family === 'IPv4' &&
        ip.cidr?.endsWith('/' + bits) && subnet.check(ip.address))?.address
    },
  }
}

export function listen(app, host, port, wifi) {
  const server = createServer((req, res) => {
    if (wifi && !wifi.includes(req.socket.remoteAddress)) return fail(res, 403)
    app(req, res)
  })
  return new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen({ host, port, exclusive: true }, () => resolve(server))
  })
}
