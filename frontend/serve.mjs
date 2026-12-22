import { readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { build } from 'vite'
import { dashboard, listen, wifiNetwork } from './dashboard.mjs'

const root = fileURLToPath(new URL('.', import.meta.url))
const port = 5173
const bundle = await build({ root, build: { write: false } })
const files = new Map(bundle.output.map(item => ['/' + item.fileName, item.type === 'chunk' ? item.code : item.source]))
for (const name of ['favicon.svg', 'icons.svg']) {
  files.set('/' + name, await readFile(new URL('./public/' + name, import.meta.url)))
}
const app = dashboard(files)
await listen(app, '127.0.0.1', port)
await listen(app, '::1', port)
console.log(`Dashboard: http://localhost:${port}/`)

let wifi
try {
  wifi = wifiNetwork(JSON.parse(await readFile(new URL('../wifi.local', import.meta.url), 'utf8')))
} catch (error) {
  if (error.code !== 'ENOENT') console.error('Wi-Fi disabled. Check wifi.local:', error.message)
}

if (wifi) {
  let active
  async function refresh() {
    try {
      const address = wifi.address()
      if (address === active?.address()?.address) return
      if (active) {
        active.close()
        active.closeAllConnections()
        active = undefined
      }
      if (address) {
        active = await listen(app, address, port, wifi)
        console.log(`Wi-Fi: http://${address}:${port}/ — no login; connected peers have owner access.`)
      }
    } catch (error) {
      console.error('Wi-Fi dashboard unavailable:', error.message)
    } finally {
      setTimeout(refresh, 5000).unref()
    }
  }
  await refresh()
}
