// Launched by FeedbackAcceptanceIT. Serve the production build inside Chrome,
// forwarding only its API calls to the isolated random-port Spring test server.
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { createInterface } from 'node:readline'
import { setTimeout as sleep } from 'node:timers/promises'
import { api, signIn, close, errors } from './acceptance.mjs'

const root = '/api/v1/feedback'
const { TEST_TENANT } = process.env

async function login(user) {
  const { page, button, headers: auth } = await signIn(user, '/feedback')
  await button('已发布').waitFor({timeout: 10000}).catch(error => {
    console.error(user, new URL(page.url()).pathname, 'workspace unavailable')
    throw error
  })
  const request = async (path, data, expected = 200) => {
    const headers = auth()
    if (data) Object.assign(headers, { 'Idempotency-Key': crypto.randomUUID(), 'Content-Type': 'application/json' })
    const response = await fetch(api + root + path, {
      method: data ? 'POST' : 'GET', headers, redirect: 'error', body: data ? JSON.stringify(data) : undefined,
    })
    assert.equal(response.status, expected, user + ' ' + path + ' HTTP ' + response.status)
    if (expected === 200) return response.json()
  }
  return { page, button, request, auth }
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

// Only this Node harness acts as the tool gateway. No service credential enters the SPA.
async function publishExample(lead, sales) {
  const libraries = await fetch(api + '/api/v1/knowledge-bases', { headers: lead.auth(), redirect: 'error' })
  assert.equal(libraries.status, 200)
  const [library] = await libraries.json()
  const url = api + '/api/v1/knowledge-bases/' + library.id + '/documents/' +
    process.env.TEST_DOCUMENT + '/versions/1/release'
  for (const [actor, action] of [[lead, 'SUBMIT'], [sales, 'APPROVE'], [lead, 'PUBLISH']]) {
    const response = await fetch(url, {
      method: 'POST', redirect: 'error', body: JSON.stringify({ action }),
      headers: { ...actor.auth(), 'Idempotency-Key': crypto.randomUUID(), 'Content-Type': 'application/json' },
    })
    assert.equal(response.status, 204, action)
  }
}

async function qaTools(actor, scopeCode, expectedIds) {
  async function write(path, method, body) {
    const response = await fetch(api + '/api/v1/qa/threads' + path, {
      method, redirect: 'error', body: JSON.stringify(body),
      headers: { ...actor.auth(), 'Idempotency-Key': crypto.randomUUID(), 'Content-Type': 'application/json' },
    })
    assert.equal(response.status, 200)
    return response.json()
  }
  const thread = await write('', 'POST', { title: '授权检索验收' })
  const base = thread.scope.libraries[0].id
  const bound = await write('/' + thread.id + '/bindings', 'PUT', { baseVersion: thread.version, baseIds: [base] })
  const url = api + '/internal/v1/qa/threads/' + thread.id + '/versions/' + bound.version
  const service = { 'X-QA-Key': process.env.QA_TOOL_PASSWORD }
  const response = await fetch(url + '/grant', {
    method: 'POST', redirect: 'error', headers: { ...actor.auth(), ...service },
  })
  assert.equal(response.status, 200)
  const { token } = await response.json()
  const read = async (path, status = 200) => {
    const result = await fetch(url + path, { redirect: 'error', headers: { ...service, 'X-QA-Grant': token } })
    assert.equal(result.status, status)
    assert.match(result.headers.get('cache-control'), /no-store/)
    if (status === 200) return result.json()
  }
  const scope = await read('/scope')
  assert.equal(scope.tenantId, TEST_TENANT)
  assert.equal(scope.baseId, base)
  assert.equal(scope.scopeCode, scopeCode)
  assert.deepEqual(scope.documents, [{ id: process.env.TEST_DOCUMENT, version: 1 }])
  assert.deepEqual(scope.feedback.map(row => row.id).sort(), expectedIds.toSorted())
  const latest = await read('/latest')
  assert.deepEqual(latest.feedback.map(row => row.id).sort(), expectedIds.toSorted())
  assert.ok(latest.feedback.every(row => !('rawMessage' in row) && !('customerRef' in row)))
  read.delegation = { thread: thread.id, version: bound.version, grant: token }
  return read
}

async function verifyRetrieval(sales, lead, own, other) {
  const ai = spawn('uv', ['--directory', '../../Backend/Python/insurepulse-ai',
    'run', '--locked', '--offline', '--extra', 'vector', 'python', 'tests/qa_acceptance.py'],
    { stdio: ['pipe', 'inherit', 'inherit'], windowsHide: true })
  const done = new Promise((resolve, reject) => {
    ai.once('error', reject)
    ai.once('close', resolve)
  })
  ai.stdin.end(JSON.stringify({ sales: sales.delegation, lead: lead.delegation, own, other }))
  assert.equal(await done, 0, 'FastAPI retrieval acceptance failed')
}

async function searchWithQaGrant(read, expected) {
  const { feedback } = await read('/scope')
  const scope = feedback.map(({ id, version }) => ({ id, revision: version }))
  worker.stdin.write(JSON.stringify({ scope, text: expected.summary }) + '\n')
  const { dense, lexical } = await receive()
  const key = TEST_TENANT + ':' + expected.id + ':' + expected.revision
  assert.equal(dense[0], key)
  assert.equal(lexical[0], key)
  const evidence = await read('/feedback/' + expected.id + '/revisions/' + expected.revision)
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
  await publishExample(lead, a)
  const salesTools = await qaTools(a, 'A0', [idA])
  const leadTools = await qaTools(lead, 'A1', [idA, idB])
  await salesTools('/feedback/' + idB + '/revisions/1', 404)
  await searchWithQaGrant(salesTools, first)
  await searchWithQaGrant(leadTools, second)
  const latest = await publish(a, '住院医疗保险免赔额', true)
  await leadTools('/feedback/' + idA + '/revisions/1', 404)
  assert.equal((await leadTools('/latest?limit=1')).feedback[0].summary, latest.summary)
  await lead.request('/' + idA + '/revisions/1/evidence', null, 404)
  const history = await lead.request('/' + idA + '/revisions')
  assert.equal(history[1].indexState, 'SUPERSEDED')
  await waitReady(lead, 2)
  await search(lead, latest.summary, latest)
  await searchWithQaGrant(leadTools, latest)
  await verifyRetrieval(salesTools, leadTools, idA, idB)
  console.log('W5 QA real delegation, A0/A1, latest correction and dual retrieval with evidence passed')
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
  worker.stdin.end()
  await close()
  assert.equal(await exited, 0)
}
