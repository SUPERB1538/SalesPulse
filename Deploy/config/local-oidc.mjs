import { readFileSync } from 'node:fs'
import { parseEnv } from 'node:util'

const env = parseEnv(readFileSync(new URL('../../.env', import.meta.url), 'utf8'))

function origin(key, fallback) {
  const port = Number(env[key] || fallback)
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid ' + key)
  return 'http://127.0.0.1:' + port
}

export const realm = env.KEYCLOAK_REALM || 'insurepulse'
if (realm !== 'insurepulse') throw new Error('Only the local insurepulse realm is supported')
export const server = origin('KEYCLOAK_PORT', 8081)
export const issuer = server + '/realms/' + realm
export const web = origin('WEB_PORT', 5173)
export const api = origin('API_PORT', 8080)
export const callback = web + '/auth/callback'
export const clientId = 'insurepulse-web'
export const audience = 'insurepulse-api'
export const credentials = new URL('../../.local/keycloak-users.json', import.meta.url)

// Synthetic identities only. Business roles and data scopes belong to PostgreSQL.
export const accounts = [
  { username: 'sales-a', lastName: '销售', firstName: 'A' },
  { username: 'sales-b', lastName: '销售', firstName: 'B' },
  { username: 'lead-c', lastName: '主管', firstName: 'C' },
  { username: 'admin-d', lastName: '管理员', firstName: 'D' },
]
