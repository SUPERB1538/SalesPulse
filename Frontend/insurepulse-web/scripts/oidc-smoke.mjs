import assert from 'node:assert/strict'
import { createHash, createPublicKey, randomBytes, verify } from 'node:crypto'
import { once } from 'node:events'
import { createServer } from 'node:http'
import { readFileSync } from 'node:fs'
import { chromium } from 'playwright-core'
import {
  accounts, api, audience, callback, clientId, credentials, issuer, web,
} from '../../../Deploy/config/local-oidc.mjs'

const passwords = JSON.parse(readFileSync(credentials, 'utf8'))
const oidc = issuer + '/protocol/openid-connect'
const random = () => randomBytes(32).toString('base64url')
const get = url => fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(10000) })

const metadata = await (await get(issuer + '/.well-known/openid-configuration')).json()
assert.equal(metadata.issuer, issuer)
assert.equal(metadata.jwks_uri, oidc + '/certs')
const { keys } = await (await get(metadata.jwks_uri)).json()

// Test assertions only. Application verification belongs to Spring Security.
function claims(jwt, expectedAudience) {
  const [header, payload, signature] = jwt.split('.')
  const decode = value => JSON.parse(Buffer.from(value, 'base64url'))
  const { alg, kid } = decode(header)
  assert.equal(alg, 'RS256')
  const key = keys.find(item => item.kid === kid && item.use === 'sig' && item.alg === alg)
  assert.ok(key, 'Unknown signing key')
  assert.ok(verify('RSA-SHA256', Buffer.from(header + '.' + payload),
    createPublicKey({ key, format: 'jwk' }), Buffer.from(signature, 'base64url')))
  const token = decode(payload)
  assert.equal(token.iss, issuer)
  assert.equal(token.aud, expectedAudience)
  assert.ok(token.exp > Date.now() / 1000)
  assert.ok(token.sub)
  return token
}

function authorization() {
  const verifier = random()
  const params = new URLSearchParams({
    response_type: 'code', client_id: clientId, redirect_uri: callback,
    scope: 'openid profile', state: random(), nonce: random(),
    code_challenge_method: 'S256',
    code_challenge: createHash('sha256').update(verifier).digest('base64url'),
  })
  return { params, verifier }
}

for (const method of ['missing', 'plain']) {
  const { params } = authorization()
  if (method === 'missing') {
    params.delete('code_challenge')
    params.delete('code_challenge_method')
  } else {
    params.set('code_challenge_method', method)
  }
  const invalid = await get(oidc + '/auth?' + params)
  assert.equal(invalid.status, 302)
  const errorURL = new URL(invalid.headers.get('location'))
  assert.equal(errorURL.origin + errorURL.pathname, callback)
  assert.equal(errorURL.searchParams.get('state'), params.get('state'))
  assert.equal(errorURL.searchParams.get('error'), 'invalid_request')
}
const { params: unregistered } = authorization()
unregistered.set('redirect_uri', web + '/not-registered')
assert.equal((await get(oidc + '/auth?' + unregistered)).status, 400)
console.log('Rejected missing/plain PKCE and unregistered redirect URI.')

const profiles = new Map()
const expectedAccounts = new Map([
  ['sales-a', ['销售 A', 'sales', 'A0']],
  ['sales-b', ['销售 B', 'sales', 'A0']],
  ['lead-c', ['主管 C', 'team_lead', 'A1']],
  ['admin-d', ['管理员 D', 'system_admin', null]],
])

async function checkAccount(username, token) {
  const response = await fetch(api + '/api/v1/auth/me', {
    headers: { Authorization: 'Bearer ' + token },
    redirect: 'error', signal: AbortSignal.timeout(10000),
  })
  assert.equal(response.status, 200, 'Expected a bound account for ' + username)
  assert.equal(response.headers.get('cache-control'), 'no-store')
  const profile = await response.json()
  const [name, role, scope] = expectedAccounts.get(username)
  assert.equal(profile.displayName, name)
  assert.deepEqual(profile.roles, [role])
  assert.equal(profile.scopeCode, scope ?? undefined)
  assert.ok(profile.accountId && profile.teamId && profile.departmentId && profile.tenantId)
  profiles.set(username, profile)
  await checkRecords(username, token)
}

async function checkRecords(username, token) {
  const base = api + '/api/v1/access/records'
  const request = path => fetch(base + path, {
    headers: { Authorization: 'Bearer ' + token }, redirect: 'error', signal: AbortSignal.timeout(10000),
  })
  const a = '517c09a8-b100-40a0-b001-000000000001'
  const b = '517c09a8-b100-40a0-b001-000000000002'
  const expected = { 'sales-a': [a], 'sales-b': [b], 'lead-c': [a, b], 'admin-d': [] }[username]
  const response = await request('?scope=A1&accountId=' + b)
  assert.equal(response.status, 200)
  assert.equal(response.headers.get('cache-control'), 'no-store')
  const records = await response.json()
  assert.deepEqual(records.map(row => row.id).sort(), expected)
  for (const id of [a, b, '00000000-0000-0000-0000-000000000000']) {
    const detail = await request('/' + id)
    if (expected.includes(id)) {
      assert.equal(detail.status, 200)
      const body = await detail.json()
      assert.equal(body.id, id)
      assert.ok(body.detail)
    } else {
      assert.equal(detail.status, 404)
      assert.ok(!(await detail.text()).includes('客户'))
    }
  }
  console.log(username + ': ' + expected.length + ' visible records, direct detail access checked.')
}

async function checkApi(accessToken, idToken, subject) {
  const endpoint = api + '/api/v1/auth/identity'
  const request = token => fetch(endpoint, {
    headers: token ? { Authorization: 'Bearer ' + token } : {},
    redirect: 'error', signal: AbortSignal.timeout(10000),
  })
  assert.equal((await request()).status, 401, 'Expected 401 without credentials')
  assert.equal((await request(idToken)).status, 401, 'Expected 401 for a Web ID token')
  const response = await request(accessToken)
  assert.equal(response.status, 200, 'API should accept the access token')
  assert.equal(response.headers.get('cache-control'), 'no-store')
  assert.deepEqual(await response.json(), { issuer, subject })
}

async function signIn(page, username) {
  const { params, verifier } = authorization()
  await page.goto(oidc + '/auth?' + params)
  assert.ok(page.url().startsWith(issuer + '/'))
  await page.locator('#username').fill(username)
  await page.locator('#password').fill(passwords[username])
  await page.locator('#kc-login').click()
  await page.waitForURL(url => url.origin + url.pathname === callback && url.searchParams.has('code'))
  const result = new URL(page.url()).searchParams
  assert.equal(result.get('state'), params.get('state'))
  assert.ok(result.has('code'), 'Expected authorization code')

  // Exchange in Chrome so that the real client's CORS policy is exercised.
  const tokens = await page.evaluate(async ({ url, body }) => {
    const response = await fetch(url, { method: 'POST', body: new URLSearchParams(body) })
    if (!response.ok) throw new Error('Token exchange failed: HTTP ' + response.status)
    return response.json()
  }, {
    url: oidc + '/token',
    body: {
      grant_type: 'authorization_code', client_id: clientId, redirect_uri: callback,
      code: result.get('code'), code_verifier: verifier,
    },
  })
  const id = claims(tokens.id_token, clientId)
  const access = claims(tokens.access_token, audience)
  assert.equal(id.nonce, params.get('nonce'))
  assert.equal(id.preferred_username, username)
  assert.equal(access.azp, clientId)
  assert.equal(access.sub, id.sub)
  assert.ok(!access.resource_access?.['realm-management'])
  return { subject: id.sub, idToken: tokens.id_token, accessToken: tokens.access_token }
}

async function signOut(page, idToken) {
  // Keep tokens out of the browser URL.
  await page.evaluate(({ url, fields }) => {
    const form = document.createElement('form')
    form.method = 'POST'
    form.action = url
    for (const [name, value] of Object.entries(fields)) {
      const input = document.createElement('input')
      input.type = 'hidden'
      input.name = name
      input.value = value
      form.append(input)
    }
    document.body.append(form)
    form.submit()
  }, {
    url: oidc + '/logout', fields: { id_token_hint: idToken, post_logout_redirect_uri: web + '/' },
  })
  await page.waitForURL(web + '/')
  const { params } = authorization()
  params.set('prompt', 'none')
  await page.goto(oidc + '/auth?' + params)
  const result = new URL(page.url()).searchParams
  assert.equal(result.get('state'), params.get('state'))
  assert.equal(result.get('error'), 'login_required')
}

// Serve an empty callback page on the registered loopback origin without running Vite.
const landing = createServer((request, response) => {
  const path = request.url.split('?')[0]
  const allowed = request.method === 'GET' && (path === '/auth/callback' || path === '/')
  response.writeHead(allowed ? 200 : 404, {
    'Content-Type': 'text/html', 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer',
  })
  response.end('<body></body>')
})
const browser = await chromium.launch({ channel: 'chrome', headless: true })
try {
  landing.listen(Number(new URL(web).port || 80), '127.0.0.1')
  await once(landing, 'listening')
  const subjects = new Set()
  for (const { username } of accounts) {
    const context = await browser.newContext()
    const page = await context.newPage()
    page.setDefaultTimeout(15000)
    try {
      const { subject, idToken, accessToken } = await signIn(page, username)
      try {
        subjects.add(subject)
        if (process.argv.includes('--accounts')) await checkAccount(username, accessToken)
        if (process.argv.includes('--api')) {
          await checkApi(accessToken, idToken, subject)
          console.log(username + ': API identity matched, missing and ID tokens rejected.')
        }
      } finally {
        await signOut(page, idToken)
      }
      console.log(username + ': S256 login, signed tokens and logout passed.')
    } finally {
      await context.close()
    }
  }
  assert.equal(subjects.size, accounts.length)
  if (process.argv.includes('--accounts')) {
    const lead = profiles.get('lead-c')
    assert.equal(new Set([...profiles.values()].map(user => user.accountId)).size, 4)
    for (const [username, user] of profiles) {
      assert.equal(user.tenantId, lead.tenantId)
      assert.equal(user.departmentId, lead.departmentId)
      assert.equal(user.teamId, lead.teamId)
      assert.equal(user.managerAccountId, username.startsWith('sales-') ? lead.accountId : undefined)
    }
    console.log('Four business accounts, role assignments, reporting lines and A0/A1/no scope passed.')
  }
} finally {
  landing.close()
  await browser.close()
}
