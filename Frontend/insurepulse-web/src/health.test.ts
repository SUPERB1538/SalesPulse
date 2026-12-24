import { afterEach, expect, it, vi } from 'vitest'
import { appendSnapshot, checkServices, endpoint, healthyCount, parseReport } from './health'

const up = { status: 'UP', latencyMs: 4 } as const
const row = { web: up, api: up, ai: up, at: 2 }
const web = () => Response.json({ service: 'insurepulse-web', status: 'UP' })

afterEach(() => vi.unstubAllGlobals())

it('accepts actual reports, including zero ms, and rejects malformed probes', () => {
  expect(parseReport({ api: up, ai: { ...up, latencyMs: 0 } })).not.toBeNull()
  for (const ai of [null, {}, { ...up, latencyMs: -1 }, { ...up, status: 'ok' }]) {
    expect(parseReport({ api: up, ai })).toBeNull()
  }
})

it('uses only same-origin endpoints and preserves partial results on 503', async () => {
  const request = vi.fn().mockResolvedValueOnce(web()).mockResolvedValueOnce(
    Response.json({ api: up, ai: { status: 'DOWN', latencyMs: 45 } }, { status: 503 }),
  )
  vi.stubGlobal('fetch', request)
  const result = await checkServices()
  expect(request.mock.calls.map(([path]) => path)).toEqual(['/health.json', endpoint])
  expect(healthyCount(result)).toBe(2)
  expect(result.ai.status).toBe('DOWN')
})

it('does not attribute a gateway outage to the AI service', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(web()).mockRejectedValueOnce(Error()))
  const result = await checkServices()
  expect(result.api.status).toBe('UNREACHABLE')
  expect(result.ai.status).toBe('UNKNOWN')
})

it('rejects an HTML fallback as a healthy service', async () => {
  vi.stubGlobal('fetch', vi.fn().mockImplementation(() => Promise.resolve(new Response('<html>'))))
  expect(healthyCount(await checkServices())).toBe(0)
})

it('keeps at most 60 distinct check results, newest first', () => {
  const rows = Array.from({ length: 60 }, (_, at) => ({ ...row, at }))
  expect(appendSnapshot(rows, row)).toHaveLength(60)
  const result = appendSnapshot(rows, { ...row, at: 100 })
  expect(result).toHaveLength(60)
  expect(result[0].at).toBe(100)
  expect(healthyCount(result[0])).toBe(3)
})
