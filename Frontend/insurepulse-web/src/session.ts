import Keycloak from 'keycloak-js'
import type { components } from './api'

const client = new Keycloak({
  url: import.meta.env.VITE_AUTH_URL,
  realm: import.meta.env.VITE_AUTH_REALM,
  clientId: 'insurepulse-web',
})
const callback = location.origin + '/auth/callback'
const marker = 'insurepulse.signed-in'
const destination = 'insurepulse.return-to'
function workspacePath(path: string | null) {
  return path === '/ask' || path === '/workspace' || path === '/knowledge' || path === '/feedback' ? path : '/'
}
const channel = new BroadcastChannel('insurepulse.session')

export async function initialize() {
  const returning = location.pathname === '/auth/callback'
  const path = workspacePath(location.pathname)
  const restore = !returning && location.pathname === path && sessionStorage.getItem(marker) === '1'
  if (restore) sessionStorage.setItem(destination, path)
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
    if (returning) {
      history.replaceState(null, '', workspacePath(sessionStorage.getItem(destination)))
      sessionStorage.removeItem(destination)
    }
  }
}

export function signIn() {
  sessionStorage.setItem(destination, workspacePath(location.pathname))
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

export async function api(path: string, options: RequestInit = {}): Promise<Response> {
  if (!path.startsWith('/api/v1/')) throw new Error('Invalid API path')
  try {
    await client.updateToken(40)
  } catch {
    throw new ApiError(401)
  }
  if (!client.token) throw new ApiError(401)
  const response = await fetch(path, {
    ...options,
    signal: AbortSignal.any([...(options.signal ? [options.signal] : []), AbortSignal.timeout(30000)]),
    headers: { ...options.headers, Authorization: 'Bearer ' + client.token },
    redirect: 'error', cache: 'no-store',
  })
  if (!response.ok) throw new ApiError(response.status)
  return response
}

export async function read<T>(path: string, signal: AbortSignal): Promise<T> {
  return (await api(path, { signal })).json()
}

type Schemas = components['schemas']
export async function loadWorkspace(signal: AbortSignal, includeRecords: boolean) {
  const [account, records] = await Promise.all([
    read<Schemas['AccountProfile']>('/api/v1/auth/me', signal),
    includeRecords ? read<Schemas['Summary'][]>('/api/v1/access/records', signal) : [],
  ])
  return { account, records }
}

export function loadDetail(id: string, signal: AbortSignal) {
  return read<Schemas['Detail']>('/api/v1/access/records/' + encodeURIComponent(id), signal)
}
