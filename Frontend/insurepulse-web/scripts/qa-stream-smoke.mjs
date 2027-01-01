// Run through the real Java gateway, an isolated Uvicorn process, and a local model double.
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { spawn } from 'node:child_process'
import { createInterface } from 'node:readline'
import { setTimeout as sleep } from 'node:timers/promises'
import { api } from './acceptance.mjs'

async function events(response) {
  assert.equal(response.status, 200)
  assert.match(response.headers.get('content-type'), /text\/event-stream/)
  assert.match(response.headers.get('cache-control'), /no-store/)
  const raw = (await response.text()).replaceAll('\r', '')
  assert.ok(!raw.includes(process.env.QA_TOOL_PASSWORD) && !raw.includes('untrusted'))
  const frames = raw.trim().split('\n\n').filter(frame => !frame.startsWith(':'))
  const items = frames.map((frame, index) => {
    const id = frame.match(/^id:(.+)$/m)?.[1]
    assert.ok(id?.endsWith(':' + (index + 1)))
    return { event: frame.match(/^event:(.+)$/m)[1], data: JSON.parse(frame.match(/^data:(.+)$/m)[1]) }
  })
  assert.equal(items[0].event, 'qa.scope')
  assert.equal(items.at(-1).event, 'qa.done')
  return items
}

export async function verifyRetrieval(sales, lead, own, other, actor, manager) {
  let mode = 'normal'
  const held = []
  const mock = createServer(async (req, res) => {
    assert.equal(req.url, '/v1/chat/completions')
    assert.ok(!req.headers.authorization && !req.headers['x-qa-grant'])
    let body = ''
    for await (const chunk of req) body += chunk
    assert.ok(!body.includes(own) && !body.includes(other) && !body.includes(process.env.TEST_DOCUMENT))
    const { evidence } = JSON.parse(JSON.parse(body).messages[1].content)
    const claims = evidence.map(({ cite, text }) => ({ cite, quote: text }))
    if (mode === 'invalid') claims.push({ cite: 'E5', quote: 'untrusted' })
    if (mode === 'busy') return res.writeHead(503).end()
    if (mode === 'timeout') await sleep(13000)
    if (mode === 'hold') await new Promise(resolve => held.push(resolve))
    res.setHeader('Content-Type', 'application/json')
    res.end(JSON.stringify({ choices: [{ message: { content: JSON.stringify({ claims }) } }] }))
  })
  mock.listen(0, '127.0.0.1')
  await once(mock, 'listening')
  const ai = spawn('uv', ['--directory', '../../Backend/Python/insurepulse-ai',
    'run', '--locked', '--offline', '--extra', 'vector', 'python', 'tests/qa_acceptance.py'], {
    stdio: ['pipe', 'pipe', 'inherit'], windowsHide: true,
    env: { ...process.env, QA_SSE_TEST: '1', QA_PROVIDER: 'model', LLM_API_KEY: '', LLM_MODEL: 'fixture',
      LLM_BASE_URL: 'http://127.0.0.1:' + mock.address().port + '/v1' },
  })
  const done = once(ai, 'close')
  const { thread, version } = sales.delegation
  const post = (session, user, question, signal) => fetch(api + '/api/v1/qa/threads/' + session.thread + '/messages', {
    headers: { ...user.auth(), 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    method: 'POST', redirect: 'error', signal, body: JSON.stringify({ version: session.version, question }),
  })
  const ask = (question, signal) => post({ thread, version }, actor, question, signal)
  const topic = '客户对住院医疗保险免赔额的反馈'
  try {
    ai.stdin.write(JSON.stringify({ sales: sales.delegation, lead: lead.delegation, own, other }) + '\n')
    let ready = false
    for await (const line of createInterface({ input: ai.stdout })) {
      if (line === 'QA_READY') { ready = true; break }
      console.log(line)
    }
    assert.ok(ready, 'FastAPI retrieval acceptance failed')
    assert.equal((await post(sales.delegation, manager, topic)).status, 404)
    assert.equal((await post({ thread, version: version - 1 }, actor, topic)).status, 409)
    const mixed = await events(await ask('对照条款和客户反馈，住院医疗保险免赔额是多少？'))
    assert.equal(mixed.at(-1).data.status, 'answered')
    assert.deepEqual(mixed.filter(x => x.event === 'qa.citation').map(x => x.data.id).sort(),
      [process.env.TEST_DOCUMENT, own].sort())
    assert.deepEqual(mixed.map(x => x.event),
      ['qa.scope', 'qa.citation', 'qa.delta', 'qa.citation', 'qa.delta', 'qa.done'])
    assert.ok(JSON.stringify(mixed).includes('一千元'))
    const latest = await events(await ask('我的最新跟进'))
    assert.equal(latest[1].data.version, 2)
    assert.equal(latest[1].data.id, own)
    const travel = '境外旅行保险的客户反馈'
    const denied = await events(await ask(travel))
    assert.deepEqual(denied.map(x => x.event), ['qa.scope', 'qa.refusal', 'qa.done'])
    const allowed = await events(await post(lead.delegation, manager, travel))
    assert.equal(allowed[1].data.id, other)
    mode = 'invalid'
    const invalid = await events(await ask(topic))
    assert.equal(invalid[1].data.reason, 'invalid_citation')
    assert.equal(invalid.length, 3)
    mode = 'busy'
    const degraded = await events(await ask(topic))
    assert.equal(degraded[1].event, 'system.degraded')
    assert.equal(degraded.at(-1).data.status, 'sources')
    console.log('W5 SSE verified: mixed citations, A0 refusal/A1 evidence, latest, invalid reference and fallback')

    mode = 'timeout'
    const slow = await events(await post(lead.delegation, manager, travel))
    assert.equal(slow[1].event, 'system.degraded')
    assert.equal(slow.at(-1).data.status, 'sources')
    console.log('W5 model timeout returned verified sources only')

    mode = 'hold'
    const abort = new AbortController()
    const pending = await ask(topic, abort.signal)
    const otherStream = await ask(topic)
    for (let i = 0; i < 60 && held.length < 2; i++) await sleep(100)
    assert.equal(held.length, 2)
    assert.equal((await ask(topic)).status, 429)
    abort.abort()
    let replacement
    for (let i = 0; i < 14; i++) {
      await sleep(500)
      replacement = await ask('最新跟进')
      if (replacement.status !== 429) break
    }
    assert.equal((await events(replacement)).at(-1).data.status, 'answered')
    const changed = await fetch(api + '/api/v1/qa/threads/' + thread + '/bindings', {
      method: 'PUT', headers: { ...actor.auth(), 'Content-Type': 'application/json', 'Idempotency-Key': crypto.randomUUID() },
      body: JSON.stringify({ baseVersion: version, baseIds: [] }),
    })
    assert.equal(changed.status, 200)
    for (const finish of held) finish()
    const revoked = await events(otherStream)
    assert.deepEqual(revoked.map(x => x.event), ['qa.scope', 'qa.scope_changed', 'qa.done'])
    assert.equal(pending.status, 200)
    console.log('W5 SSE verified: parallel limit, abort cleanup, and revocation while generating')
  } finally {
    for (const finish of held) finish()
    ai.stdin.end()
    mock.close()
    mock.closeAllConnections()
    const [code] = await done
    assert.equal(code, 0)
  }
}
