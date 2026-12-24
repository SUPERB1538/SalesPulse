import type { components, paths } from './api'

type Report = components['schemas']['SystemHealth']
type State = components['schemas']['Probe']['status'] | 'UNKNOWN'
export type Service = 'web' | 'api' | 'ai'
export interface Probe {
  status: State
  latencyMs: number | null
}
export type Snapshot = Record<Service, Probe> & { at: number }
export const endpoint = '/api/v1/system/health' satisfies keyof paths
export const services: Service[] = ['web', 'api', 'ai']
export const statusLabel = {
  UP: '正常', DOWN: '未就绪', UNREACHABLE: '无法连接', UNKNOWN: '待确认',
}

function validProbe(value: unknown): value is Report['api'] {
  if (typeof value !== 'object' || !value) return false
  const { status, latencyMs } = value as Report['api']
  return ['UP', 'DOWN', 'UNREACHABLE'].includes(status)
    && Number.isSafeInteger(latencyMs) && latencyMs >= 0
}

export function parseReport(value: unknown): Report | null {
  if (typeof value !== 'object' || !value) return null
  const { api, ai } = value as Report
  return validProbe(api) && validProbe(ai) ? { api, ai } : null
}

async function probeWeb(): Promise<Probe> {
  const start = performance.now()
  try {
    const response = await fetch('/health.json', {
      cache: 'no-store', signal: AbortSignal.timeout(4000),
    })
    const body = await response.json()
    const up = response.ok && body.service === 'insurepulse-web' && body.status === 'UP'
    return { status: up ? 'UP' : 'DOWN', latencyMs: Math.round(performance.now() - start) }
  } catch {
    return { status: 'UNREACHABLE', latencyMs: null }
  }
}

async function probeBackend(): Promise<Record<'api' | 'ai', Probe>> {
  const ai: Probe = { status: 'UNKNOWN', latencyMs: null }
  try {
    const response = await fetch(endpoint, {
      cache: 'no-store', signal: AbortSignal.timeout(18000),
    })
    if (response.status === 200 || response.status === 503) {
      const report = parseReport(await response.json().catch(() => null))
      if (report) return report
    }
    return { api: { status: 'DOWN', latencyMs: null }, ai }
  } catch {
    // Without the Java gateway, the browser cannot determine the AI state.
    return { api: { status: 'UNREACHABLE', latencyMs: null }, ai }
  }
}

export async function checkServices(): Promise<Snapshot> {
  const [web, backend] = await Promise.all([probeWeb(), probeBackend()])
  return { web, ...backend, at: Date.now() }
}

export function healthyCount(row: Snapshot) {
  return services.filter(key => row[key].status === 'UP').length
}

export function appendSnapshot(rows: Snapshot[], next: Snapshot) {
  return [next, ...rows.filter(row => row.at !== next.at)].slice(0, 60)
}
