import { randomBytes } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { parseEnv } from 'node:util'
import { deepStrictEqual, ok } from 'node:assert/strict'
import { accounts, audience, callback, clientId, credentials, issuer, realm, server, web } from './local-oidc.mjs'

const env = parseEnv(readFileSync(new URL('../../.env', import.meta.url), 'utf8'))
const username = env.KC_BOOTSTRAP_ADMIN_USERNAME
const password = env.KC_BOOTSTRAP_ADMIN_PASSWORD
if (!username || !password) throw new Error('Missing local Keycloak admin credentials in .env')

const options = () => ({ redirect: 'error', signal: AbortSignal.timeout(30000) })
const auth = await fetch(server + '/realms/master/protocol/openid-connect/token', {
  ...options(),
  method: 'POST',
  body: new URLSearchParams({ grant_type: 'password', client_id: 'admin-cli', username, password }),
})
if (!auth.ok) throw new Error('Local Keycloak admin login failed: HTTP ' + auth.status)
const { access_token, refresh_token } = await auth.json()

async function admin(path, init) {
  const response = await fetch(server + '/admin/realms' + path, {
    ...options(), ...init,
    headers: { Authorization: 'Bearer ' + access_token, 'Content-Type': 'application/json' },
  })
  if (!response.ok && !(path === '/' + realm && response.status === 404)) {
    throw new Error('Keycloak admin API ' + path + ' returned HTTP ' + response.status)
  }
  return response
}

const common = {
  enabled: true, protocol: 'openid-connect', implicitFlowEnabled: false,
  directAccessGrantsEnabled: false, serviceAccountsEnabled: false, fullScopeAllowed: false,
}
const clients = [
  { ...common, clientId: audience, bearerOnly: true, standardFlowEnabled: false },
  {
    ...common, clientId, publicClient: true, standardFlowEnabled: true,
    redirectUris: [callback], webOrigins: [web],
    attributes: {
      'pkce.code.challenge.method': 'S256',
      'post.logout.redirect.uris': web + '/',
    },
    defaultClientScopes: ['basic', 'profile'],
    optionalClientScopes: [],
    protocolMappers: [{
      name: 'API audience', protocol: 'openid-connect', protocolMapper: 'oidc-audience-mapper',
      config: {
        'included.client.audience': audience,
        'access.token.claim': 'true',
        'id.token.claim': 'false',
      },
    }],
  },
]

function seedUsers() {
  if (!existsSync(credentials)) {
    const passwords = Object.fromEntries(accounts.map(({ username }) =>
      [username, randomBytes(24).toString('base64url')]))
    mkdirSync(new URL('.', credentials), { recursive: true, mode: 0o700 })
    writeFileSync(credentials, JSON.stringify(passwords, null, 2) + '\n', { flag: 'wx', mode: 0o600 })
  }
  const passwords = JSON.parse(readFileSync(credentials, 'utf8'))
  return accounts.map(user => {
    const value = passwords[user.username]
    ok(typeof value === 'string' && value.length >= 16, 'Missing or invalid local seed password')
    return {
      ...user, enabled: true, emailVerified: true, email: user.username + '@example.invalid',
      credentials: [{ type: 'password', value, temporary: false }],
    }
  })
}

async function setup() {
  // One import on an empty installation. Never reset users or replace an existing realm.
  const existing = await admin('/' + realm)
  if (existing.status === 404) {
    await admin('', {
      method: 'POST',
      body: JSON.stringify({
        realm, enabled: true, displayName: '保脉 InsurePulse',
        registrationAllowed: false, resetPasswordAllowed: false, rememberMe: false,
        internationalizationEnabled: true, supportedLocales: ['zh-CN', 'en'], defaultLocale: 'zh-CN',
        clients, users: seedUsers(),
      }),
    })
    console.log('Created local insurepulse realm.')
  } else {
    console.log('Existing realm found. Checking configuration without modifying it.')
  }

  const current = await (await admin('/' + realm)).json()
  ok(current.enabled && !current.registrationAllowed, 'Check realm settings')
  for (const expected of clients) {
    const [actual] = await (await admin('/' + realm + '/clients?clientId=' + expected.clientId)).json()
    ok(actual, 'Missing client ' + expected.clientId)
    for (const [key, value] of Object.entries(expected)) {
      if (key === 'attributes' || key === 'protocolMappers') continue
      const observed = actual[key]
      const label = expected.clientId + ': check ' + key
      if (Array.isArray(value)) deepStrictEqual(observed?.toSorted(), value.toSorted(), label)
      else deepStrictEqual(observed, value, label)
    }
    for (const [key, value] of Object.entries(expected.attributes ?? {})) {
      deepStrictEqual(actual.attributes[key], value, 'Check ' + key)
    }
    for (const mapper of expected.protocolMappers ?? []) {
      const match = actual.protocolMappers?.find(item => item.name === mapper.name)
      ok(match?.protocolMapper === mapper.protocolMapper, 'Check API audience mapper')
      for (const [key, value] of Object.entries(mapper.config)) deepStrictEqual(match.config[key], value)
    }
  }
  const subjects = {}
  for (const user of accounts) {
    const [record] = await (await admin('/' + realm + '/users?exact=true&username=' + user.username)).json()
    ok(record?.enabled && record.username === user.username && record.id, 'Check user ' + user.username)
    subjects[user.username] = record.id
  }
  ok(existsSync(credentials), 'Existing realm: restore .local/keycloak-users.json or update it manually')
  console.log('Verified both OIDC clients and four enabled users. Local passwords: .local/keycloak-users.json')
  if (process.argv.includes('--subjects')) console.log(JSON.stringify({ issuer, subjects }))
}

try {
  await setup()
} finally {
  const logout = await fetch(server + '/realms/master/protocol/openid-connect/logout', {
    ...options(),
    method: 'POST',
    body: new URLSearchParams({ client_id: 'admin-cli', refresh_token }),
  })
  if (!logout.ok) throw new Error('Admin logout failed: HTTP ' + logout.status)
}
