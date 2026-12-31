// Launched by FeedbackAcceptanceIT. Serve the production build inside Chrome,
// forwarding only its API calls to the isolated random-port Spring test server.
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { createInterface } from 'node:readline'
import { setTimeout as sleep } from 'node:timers/promises'
import { chromium } from 'playwright-core'
import { credentials, issuer, web } from '../../../Deploy/config/local-oidc.mjs'

const { API_PORT, TEST_TENANT, POSTGRES_DB } = process.env
assert.match(POSTGRES_DB, /^insurepulse_w4_[0-9a-f]{32}$/)
assert.match(TEST_TENANT, /^[0-9a-f-]{36}$/)
assert.match(API_PORT, /^[0-9]+$/)
const api = 'http://127.0.0.1:' + API_PORT
const root = '/api/v1/feedback'
const passwords = JSON.parse(readFileSync(credentials, 'utf8'))
// Chrome follows the IdP's 302 outside Playwright's initial route. Listen
// only for the registered loopback callback, never for general site traffic.
const callback = createServer((req, res) => {
  if (req.method !== 'GET' || req.url !== '/auth/callback') return res.writeHead(404).end()
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' })
  res.end(readFileSync('dist/index.html'))
})
callback.listen(Number(new URL(web).port), '127.0.0.1')
await once(callback, 'listening')
callback.unref()
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const errors = []

async function login(user) {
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
  await page.goto(web + '/feedback')
  await button('使用企业账号登录').click()
  await page.locator('#username').waitFor()
  assert.ok(page.url().startsWith(issuer + '/'))
  await page.locator('#username').fill(user)
  await page.locator('#password').fill(passwords[user])
  await page.locator('#kc-login').click()
  await button('已发布').waitFor({timeout: 10000}).catch(error => {
    console.error(user, new URL(page.url()).pathname, 'workspace unavailable')
    throw error
  })
  const request = async (path, data, expected = 200) => {
    const headers = { authorization }
    if (data) Object.assign(headers, { 'Idempotency-Key': crypto.randomUUID(), 'Content-Type': 'application/json' })
    const response = await fetch(api + root + path, {
      method: data ? 'POST' : 'GET', headers, redirect: 'error', body: data ? JSON.stringify(data) : undefined,
    })
    assert.equal(response.status, expected, user + ' ' + path + ' HTTP ' + response.status)
    if (expected === 200) return response.json()
  }
  return { page, button, request }
}

async function draft({ page, button }, text) {
  await page.locator('#progress').fill(text)
  const saved = page.waitForResponse(r => new URL(r.url()).pathname === root + '/drafts' && r.request().method() === 'POST')
  await button('保存草稿').click()
  const data = await (await saved).json()
  await button('手动核对').waitFor()
  return data.draftId
}

async function publish({ page, button }, summary, revise = false) {
  await button(revise ? '更正反馈' : '手动核对').click()
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('摘要').fill(summary)
  await dialog.getByRole('checkbox').check()
  const saved = page.waitForResponse(r => r.url().endsWith(revise ? '/revise' : '/publish'))
  await button(revise ? '确认更正' : '确认并发布').click()
  const result = await (await saved).json()
  assert.equal(result.indexState, 'PENDING')
  await page.locator('.feedback-details').getByText(summary, { exact: true }).waitFor()
  return result
}

function p95(values) {
  return Math.round(values.toSorted((a,b) => a-b)[Math.ceil(values.length * 0.95) - 1])
}

const worker = spawn('uv', ['--directory', '../../Backend/Python/insurepulse-worker',
  'run', '--locked', '--offline', '--extra', 'vector', 'python', 'tests/feedback_acceptance.py'],
  { stdio: ['pipe', 'pipe', 'inherit'], windowsHide: true })
const exited = new Promise(resolve => worker.on('close', resolve))
const lines = createInterface({ input: worker.stdout })[Symbol.asyncIterator]()
async function receive() {
  const { value, done } = await lines.next()
  assert.ok(!done, 'Worker exited before replying')
  return JSON.parse(value)
}

async function search(actor, text, expected) {
  const scope = await actor.request('/indexed')
  worker.stdin.write(JSON.stringify({ scope, text }) + '\n')
  const { dense, lexical } = await receive()
  if (!expected) {
    assert.deepEqual([dense, lexical], [[], []])
    return
  }
  const key = TEST_TENANT + ':' + expected.id + ':' + expected.revision
  assert.equal(dense[0], key)
  assert.equal(lexical[0], key)
  const allowed = new Set(scope.map(r => TEST_TENANT + ':' + r.id + ':' + r.revision))
  assert.ok([...dense, ...lexical].every(hit => allowed.has(hit)))
  const evidence = await actor.request('/' + expected.id + '/revisions/' + expected.revision + '/evidence')
  assert.equal(evidence.summary, expected.summary)
}

async function waitReady(actor, count) {
  for (let i = 0; i < 100; i++) {
    const rows = await actor.request('')
    if (rows.length === count && rows.every(row => row.indexState === 'READY')) return rows
    await sleep(500)
  }
  throw Error('Timed out waiting for dual indexing')
}

try {
  const [a, b, lead, admin] = await Promise.all(['sales-a', 'sales-b', 'lead-c', 'admin-d'].map(login))
  console.log('W4 four Keycloak sessions active')
  const idA = await draft(a, '客户询问重疾险缴费期限')
  const idB = await draft(b, '客户咨询境外旅行保险')
  await b.request('/drafts/' + idA, null, 404)
  await a.request('/drafts/' + idB, null, 404)
  await lead.request('/drafts/' + idA, null, 403)
  assert.deepEqual(await lead.request(''), [])
  const first = await publish(a, '重疾险缴费期限')
  const second = await publish(b, '境外旅行保险')
  assert.equal(first.id, idA)
  assert.equal(second.id, idB)
  const ready = await receive()
  assert.ok(ready.ready)
  console.log('W4 worker device', ready.device)
  await waitReady(lead, 2)
  for (const [actor, own, other] of [[a, first, second], [b, second, first]]) {
    assert.deepEqual((await actor.request('')).map(row => row.id), [own.id])
    await actor.request('/' + other.id + '/revisions', null, 404)
    await actor.request('/' + other.id + '/revisions/1/evidence', null, 404)
    await actor.page.bringToFront()
    await actor.page.getByText('可检索', { exact: true }).waitFor()
    assert.equal(await actor.page.getByText(other.summary).count(), 0)
    await search(actor, own.summary, own)
  }
  await lead.button('已发布').click()
  await lead.page.getByText(first.summary, { exact: true }).waitFor()
  await lead.page.getByText(second.summary, { exact: true }).waitFor()
  assert.equal(await lead.button('更正反馈').count(), 0)
  await lead.request('/' + idA + '/revisions/1/revise', {confirmed: true, summary: '不可代改'}, 403)
  assert.deepEqual(await admin.request(''), [])
  await admin.request('/' + idA + '/revisions/1/evidence', null, 404)
  await search(admin, first.summary)
  await search(lead, second.summary, second)
  const latest = await publish(a, '住院医疗保险免赔额', true)
  await lead.request('/' + idA + '/revisions/1/evidence', null, 404)
  const history = await lead.request('/' + idA + '/revisions')
  assert.equal(history[1].indexState, 'SUPERSEDED')
  await waitReady(lead, 2)
  await search(lead, latest.summary, latest)
  console.log('W4 private drafts, A0, A1, admin, immutable history and stale evidence passed')

  const publishMs = [], queryMs = [], ids = new Set()
  for (let i = 1; i <= 20; i++) {
    const note = '合成样例第' + i + '份家庭财产保险续保安排'
    const row = await a.request('/drafts', { rawMessage: note })
    const start = performance.now()
    const receipt = await a.request('/drafts/' + row.draftId + '/versions/1/publish', { confirmed: true, summary: note })
    publishMs.push(performance.now() - start)
    ids.add(receipt.id)
  }
  const rows = (await waitReady(lead, 22)).filter(row => ids.has(row.id))
  assert.equal(rows.length, 20)
  const indexMs = rows.map(row => Date.parse(row.indexedAt) - Date.parse(row.confirmedAt))
  assert.ok(indexMs.every(ms => ms >= 0))
  for (let i = 0; i < 20; i++) {
    const item = i % 2 === 0 ? latest : second
    const start = performance.now()
    await search(lead, item.summary, item)
    queryMs.push(performance.now() - start)
  }
  assert.deepEqual(errors, [])
  console.log('W4 p95 ms (n=20)', JSON.stringify({
    publish: p95(publishMs), confirmedToIndexed: p95(indexMs), authorizedDualSearch: p95(queryMs),
  }))
} catch (error) {
  console.error(error.message.split('\n').slice(0, 6).join('\n').replace(/\?\S+/g, '?[redacted]'))
  process.exitCode = 1
} finally {
  callback.close()
  worker.stdin.end()
  await browser.close()
  assert.equal(await exited, 0)
}
