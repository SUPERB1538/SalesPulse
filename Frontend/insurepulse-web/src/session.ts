import Keycloak from 'keycloak-js'
import type { components } from './api'

const client = new Keycloak({
  url: import.meta.env.VITE_AUTH_URL,
  realm: import.meta.env.VITE_AUTH_REALM,
  clientId: 'insurepulse-web',
})
const callback = location.origin + '/auth/callback'
const marker = 'insurepulse.signed-in'
const channel = new BroadcastChannel('insurepulse.session')

export async function initialize() {
  const returning = location.pathname === '/auth/callback'
  const restore = !returning && location.pathname === '/' && sessionStorage.getItem(marker) === '1'
  // Only a sign-in hint survives refresh. The adapter keeps tokens in memory.
  sessionStorage.removeItem(marker)
  try {
    const active = await client.init({
      redirectUri: callback, pkceMethod: 'S256', flow: 'standard', checkLoginIframe: false,
      onLoad: restore ? 'check-sso' : undefined, logoutMethod: 'POST',
    })
    if (active) sessionStorage.setItem(marker, '1')
    return active
  } finally {
    if (returning) history.replaceState(null, '', '/')
  }
}

export function signIn() {
  return client.login({ redirectUri: callback, locale: 'zh-CN' })
}

function reset() {
  sessionStorage.removeItem(marker)
  client.clearToken()
  location.replace('/')
}

channel.onmessage = event => { if (event.data === 'logout') reset() }
window.addEventListener('pageshow', event => { if (event.persisted) location.reload() })

export async function signOut() {
  sessionStorage.removeItem(marker)
  channel.postMessage('logout')
  await client.logout({ redirectUri: location.origin + '/' })
}

export class ApiError extends Error {
  constructor(readonly status: number) { super('HTTP ' + status) }
}

async function read<T>(path: string, signal: AbortSignal): Promise<T> {
  try {
    await client.updateToken(40)
  } catch {
    throw new ApiError(401)
  }
  if (!client.token) throw new ApiError(401)
  const response = await fetch(path, {
    signal: AbortSignal.any([signal, AbortSignal.timeout(12000)]),
    headers: { Authorization: 'Bearer ' + client.token },
    redirect: 'error', cache: 'no-store',
  })
  if (!response.ok) throw new ApiError(response.status)
  return response.json()
}

type Schemas = components['schemas']
export async function loadWorkspace({ signal }: { signal: AbortSignal }) {
  const [account, records] = await Promise.all([
    read<Schemas['AccountProfile']>('/api/v1/auth/me', signal),
    read<Schemas['Summary'][]>('/api/v1/access/records', signal),
  ])
  return { account, records }
}

export function loadDetail(id: string, signal: AbortSignal) {
  return read<Schemas['Detail']>('/api/v1/access/records/' + encodeURIComponent(id), signal)
}
