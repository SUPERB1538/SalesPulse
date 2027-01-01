import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { chromium } from 'playwright-core'
import { credentials, issuer, web } from '../../../Deploy/config/local-oidc.mjs'

const { API_PORT, TEST_TENANT, POSTGRES_DB } = process.env
assert.match(POSTGRES_DB, /^insurepulse_w4_[0-9a-f]{32}$/)
assert.match(TEST_TENANT, /^[0-9a-f-]{36}$/)
assert.match(API_PORT, /^[0-9]+$/)
export const api = 'http://127.0.0.1:' + API_PORT
const passwords = JSON.parse(readFileSync(credentials, 'utf8'))
// Chrome follows the IdP redirect outside Playwright's initial route. Keep the
// registered origin but map its port only inside this test browser.
const callback = createServer((req, res) => {
  if (req.method !== 'GET' || req.url !== '/auth/callback') return res.writeHead(404).end()
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' })
  res.end(readFileSync('dist/index.html'))
})
callback.listen(0, '127.0.0.1')
await once(callback, 'listening')
callback.unref()
const browser = await chromium.launch({
  channel: 'chrome', headless: true,
  args: ['--host-resolver-rules=MAP ' + new URL(web).host + ' 127.0.0.1:' + callback.address().port],
})
export const errors = []

export async function signIn(user, path) {
  const page = await browser.newPage()
  page.setDefaultTimeout(20000)
  page.on('pageerror', error => { errors.push(error.name); console.error(user, error.name) })
  let authorization
  await page.route(web + '/**', async route => {
    const { pathname: path, search } = new URL(route.request().url())
    if (path.startsWith('/api/v1/')) {
      authorization = await route.request().headerValue('authorization')
      const response = await route.fetch({ url: api + path + search, maxRedirects: 0 })
      return route.fulfill({ response })
    }
    if (path === '/pulse.svg') return route.fulfill({ path: 'dist/pulse.svg' })
    if (/^\/assets\/[a-zA-Z0-9_.-]+$/.test(path)) return route.fulfill({ path: 'dist' + path })
    return route.fulfill({ path: 'dist/index.html' })
  })
  const button = name => page.getByRole('button', { name, exact: true })
  await page.goto(web + path)
  await button('使用企业账号登录').click()
  await page.locator('#username').waitFor()
  assert.ok(page.url().startsWith(issuer + '/'))
  await page.locator('#username').fill(user)
  await page.locator('#password').fill(passwords[user])
  await page.locator('#kc-login').click()
  await page.getByRole('navigation', { name: '工作区' }).waitFor()
  return { page, button, headers: () => ({ authorization }) }
}

export async function close() {
  callback.close()
  await browser.close()
}
