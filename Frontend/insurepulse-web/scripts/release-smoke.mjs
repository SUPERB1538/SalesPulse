// Explicit local-only fixture. Use real user endpoints for all workflow transitions.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { setTimeout as sleep } from 'node:timers/promises'
import { api } from '../../../Deploy/config/local-oidc.mjs'

const base = '517c09a8-b100-40a0-b003-000000000001'
const root = api + '/api/v1/knowledge-bases/' + base
const documents = root + '/documents'

function request(token, path, options = {}) {
  return fetch(path, {
    ...options, headers: { ...options.headers, Authorization: 'Bearer ' + token },
    redirect: 'error', signal: AbortSignal.timeout(20000),
  })
}

async function read(token, path) {
  const result = await request(token, path)
  assert.equal(result.status, 200, path)
  return result.json()
}

// The synthetic upload has a fresh key per run. Grant only this new document,
// only for this reviewer. The ACL expires even if the test process is interrupted.
export function fixture(id, key, reviewer, grant, ui = false) {
  for (const value of [id, key, reviewer]) assert.match(value, /^[a-f0-9-]{36}$/)
  const match = `SELECT tenant_id, document_id, '${reviewer}'::uuid AS account_id
    FROM insurepulse.document_version WHERE document_id = '${id}' AND version_no = 1
      AND request_key = '${ui ? '' : 'w3-release-'}${key}'
      AND filename = '${ui ? '产品说明书（脱敏）.txt' : 'release-test.txt'}'`
  const grantSql = `
    INSERT INTO insurepulse.document_reviewer ${match};
    INSERT INTO insurepulse.document_acl (tenant_id, document_id, account_id, effect, valid_until)
      SELECT x.*, 'allow', now() + interval '5 minutes' FROM (${match}) x;`
  const revokeSql = `
    DELETE FROM insurepulse.document_reviewer WHERE (tenant_id, document_id, account_id) IN (${match});
    DELETE FROM insurepulse.document_acl WHERE effect = 'allow' AND (tenant_id, document_id, account_id) IN (${match});`
  execFileSync('docker', ['exec', '-i', '--user', 'postgres', 'SalesPulse-postgres',
    'psql', '-X', '-U', 'postgres', '-d', 'insurepulse', '-v', 'ON_ERROR_STOP=1'],
  { input: 'BEGIN;\n' + (grant ? grantSql : revokeSql) + '\nCOMMIT;\n' })
}

async function upload(token, url, key, text) {
  const body = new FormData()
  body.set('file', new Blob([text]), 'release-test.txt')
  const result = await request(token, url, { body, method: 'POST', headers: { 'Idempotency-Key': key } })
  assert.equal(result.status, 201)
  return result.json()
}

export async function checkRelease(lead, sales, profile) {
  const reviewer = await read(sales, api + '/api/v1/auth/me')
  const key = randomUUID()
  const text = '合成测试说明。保障期限为一年。'
  const { documentId } = await upload(lead, documents, 'w3-release-' + key, text)
  const versions = documents + '/' + documentId + '/versions'
  const path = v => versions + '/' + v
  const chunk = v => path(v) + '/chunks/1'
  const history = () => read(lead, versions)
  const waitFor = async (v, state) => {
    for (let i = 0; i < 90; i++) {
      const row = (await history()).find(item => item.version === v)
      if (row.searchState === state) return
      await sleep(1000)
    }
    throw Error('Timed out waiting for ' + state)
  }
  const validUntil = new Date(Date.now() + 3600000).toISOString()
  const change = async (token, v, action, status = 204) => {
    const body = action === 'PUBLISH' && v === 2 ? { action, validUntil } : { action }
    const result = await request(token, path(v) + '/release', {
      method: 'POST', body: JSON.stringify(body),
      headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key + '-' + v + '-' + action },
    })
    assert.equal(result.status, status, action)
  }
  assert.equal((await request(sales, versions)).status, 404)
  fixture(documentId, key, reviewer.accountId, true)
  try {
    for (const v of [1, 2]) {
      if (v === 2) {
        await upload(lead, versions, key + '-revision', text.replace('一年', '两年'))
        assert.equal((await read(sales, chunk(1))).body, text)
      }
      await waitFor(v, 'READY')
      assert.equal((await request(lead, chunk(v))).status, 404)
      assert.equal((await request(lead, path(v) + '/download')).status, 404)
      await change(lead, v, 'SUBMIT')
      await change(lead, v, 'APPROVE', 403)
      await change(lead, v, 'PUBLISH', 409)
      const [preview] = await read(sales, path(v) + '/review')
      await change(sales, v, 'APPROVE')
      await change(lead, v, 'PUBLISH')
      await change(lead, v, 'PUBLISH')
      const published = (await read(sales, root + '/published')).filter(row => row.documentId === documentId)
      assert.deepEqual(published.map(row => row.version), [v])
      if (v === 2) assert.equal(Date.parse(published[0].validUntil), Date.parse(validUntil))
      assert.deepEqual(await read(sales, chunk(v)), preview)
      assert.equal((await request(sales, path(v) + '/download')).status, 404)
      const original = await request(lead, path(v) + '/download')
      assert.equal(original.status, 200)
      assert.match(original.headers.get('content-disposition'), /^attachment/)
      assert.match(original.headers.get('cache-control'), /no-store/)
      assert.equal(await original.text(), v === 1 ? text : text.replace('一年', '两年'))
      if (v === 2) assert.equal((await request(lead, path(1) + '/download')).status, 404)
      if (v === 2) assert.equal((await request(lead, chunk(1))).status, 404)
      const result = execFileSync('uv', [
        '--directory', '../../Backend/Python/insurepulse-worker', 'run', '--locked', '--extra', 'vector',
        'python', 'tests/release_smoke.py',
      ], { input: JSON.stringify({ tenant: profile.tenantId, base, published, expected: preview.chunkId }), encoding: 'utf8' })
      console.log(result.trim())
    }
    await change(lead, 2, 'WITHDRAW')
    assert.equal((await request(sales, chunk(2))).status, 404)
    assert.equal((await request(lead, path(2) + '/download')).status, 404)
    await waitFor(1, 'PURGED')
    await waitFor(2, 'PURGED')
    assert.deepEqual((await history()).map(row => row.releaseState), ['WITHDRAWN', 'REPLACED'])
    console.log('Independent review, switch, immediate withdrawal and both index cleanups passed.')
  } finally {
    fixture(documentId, key, reviewer.accountId, false)
  }
  assert.equal((await request(sales, versions)).status, 404)
}
