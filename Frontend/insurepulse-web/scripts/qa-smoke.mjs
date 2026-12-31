import assert from 'node:assert/strict'
import { api, close, errors, signIn } from './acceptance.mjs'

const path = '/api/v1/qa/threads'
const unrelated = []
async function login(user, scope, allowed) {
  const actor = await signIn(user, '/')
  const { page } = actor
  await page.getByRole('heading', { name: '问保脉' }).waitFor()
  assert.equal(new URL(page.url()).pathname, '/ask')
  await page.getByText(scope, { exact: true }).waitFor()
  if (allowed) await page.getByText('新建对话后可勾选').waitFor()
  else await page.getByText('暂无可绑定的知识库').waitFor()
  assert.equal(await page.getByRole('checkbox').count(), allowed ? 1 : 0)
  unrelated.push(...await page.evaluate(() => performance.getEntriesByType('resource')
    .map(e => new URL(e.name).pathname).filter(p => /^\/api\/v1\/(access|feedback)/.test(p))))
  return actor
}

async function create({ page, button }, title) {
  await button('新对话').click()
  await page.getByLabel('对话标题').fill(title)
  const created = page.waitForResponse(r => r.url().endsWith(path) && r.request().method() === 'POST')
  await button('创建').click()
  const result = await (await created).json()
  await page.getByRole('heading', { name: title, exact: true }).waitFor()
  return result
}

function update(actor, id, baseVersion, baseIds, key = crypto.randomUUID()) {
  return fetch(api + path + '/' + id + '/bindings', {
    method: 'PUT', headers: { ...actor.headers(), 'Content-Type': 'application/json', 'Idempotency-Key': key },
    body: JSON.stringify({ baseVersion, baseIds }),
  })
}

try {
  const [a, b, lead, admin] = await Promise.all([
    login('sales-a', 'A0 本人', true), login('sales-b', 'A0 本人', false),
    login('lead-c', 'A1 本人及直属团队', true), login('admin-d', '无客户明细权限', false),
  ])
  assert.deepEqual(unrelated, [])
  const { page } = a
  await page.bringToFront()
  const first = await create(a, '续保条款核对')
  assert.deepEqual(first.baseIds, [])
  const base = first.scope.libraries[0].id
  const box = page.getByRole('checkbox')
  await box.click()
  await page.getByText('已绑定 1 个知识库').waitFor()
  const second = await create(a, '重疾险等待期')
  assert.deepEqual(second.baseIds, [base])
  await page.reload()
  await page.getByRole('heading', { name: second.title }).waitFor()
  assert.ok(await box.isChecked())
  for (const width of [1440, 1024, 881, 768, 681, 411, 390, 320]) {
    await page.setViewportSize({ width, height: 850 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'overflow at ' + width)
    if (process.env.CAPTURE_DIR) await page.screenshot({
      path: process.env.CAPTURE_DIR + '/ask-' + width + '.png', fullPage: true,
    })
  }
  await box.click()
  await page.getByText('已绑定 0 个知识库').waitFor()
  await page.getByRole('button', { name: /续保条款核对/ }).click()
  await page.getByText('已绑定 1 个知识库').waitFor()
  assert.ok(await box.isChecked())
  for (const actor of [lead, b, admin]) {
    const headers = actor.headers()
    assert.deepEqual(await (await fetch(api + path, { headers })).json(), [])
    assert.equal((await fetch(api + path + '/' + first.id, { headers })).status, 404)
    assert.equal((await update(actor, first.id, 2, [])).status, 404)
  }
  const other = await create(b, '私人对话')
  assert.equal((await update(b, other.id, 1, [base])).status, 403)
  const writes = await Promise.all([update(a, first.id, 2, []), update(a, first.id, 2, [base])])
  assert.deepEqual(writes.map(r => r.status).sort(), [200, 409])
  const key = crypto.randomUUID()
  const retries = await Promise.all([update(a, first.id, 3, [], key), update(a, first.id, 3, [], key)])
  for (const response of retries) {
    assert.equal(response.status, 200)
    assert.equal((await response.json()).version, 4)
  }
  await page.getByRole('link', { name: '工作台' }).click()
  await page.getByRole('heading', { name: '我的工作台' }).waitFor()
  await page.getByRole('link', { name: '问保脉' }).click()
  await page.getByText('已绑定 0 个知识库').waitFor()
  assert.deepEqual(errors, [])
  console.log('W5 four logins, independent home, scope, bindings, reload, concurrent updates, isolation and 8 widths passed')
} catch (error) {
  console.error(error.message.split('\n').slice(0, 7).join('\n').replace(/\?\S+/g, '?[redacted]'))
  process.exitCode = 1
} finally {
  await close()
}
