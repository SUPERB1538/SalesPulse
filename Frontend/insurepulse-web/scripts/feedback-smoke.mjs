import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { chromium } from 'playwright-core'
import { credentials, issuer, web } from '../../../Deploy/config/local-oidc.mjs'

const passwords = JSON.parse(readFileSync(credentials, 'utf8'))
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const endpoint = web + '/api/v1/feedback/drafts'
const errors = []
const tag = crypto.randomUUID().slice(0, 8)
const rawMessage = '客户希望了解保障范围。\n周五回访 · ' + tag
let id
try {
  const page = await browser.newPage({ baseURL: web })
  page.on('pageerror', error => errors.push(error.name))
  page.setDefaultTimeout(15000)
  const button = name => page.getByRole('button', { name, exact: true })
  await page.goto('/feedback')
  for (const user of ['sales-a', 'sales-b', 'lead-c', 'admin-d']) {
    await button('使用企业账号登录').click()
    await page.locator('#username').waitFor()
    assert.ok(page.url().startsWith(issuer + '/'))
    await page.locator('#username').fill(user)
    await page.locator('#password').fill(passwords[user])
    await page.locator('#kc-login').click()
    if (user !== 'sales-a') await page.getByRole('link', { name: '销售反馈' }).click()
    const sales = user.startsWith('sales')
    await page.getByText(sales ? '快速录入' : '无法使用私人草稿', { exact: true }).waitFor()
    assert.equal(page.url(), web + '/feedback')
    const notes = page.locator('#progress')
    if (user === 'sales-a') {
      await page.getByLabel('客户引用').selectOption('CUST-7F3A')
      await page.getByLabel('跟进产品').selectOption('CI')
      await notes.fill(rawMessage)
      await page.getByLabel(/下一步/).fill('周五电话回访')
      // Simulate losing the response after the API committed the first request.
      let committed
      await page.route(endpoint, async route => {
        if (route.request().method() !== 'POST' || committed) return route.continue()
        const result = await route.fetch()
        committed = await result.json()
        await route.fulfill({ status: 503, body: '' })
      })
      await button('保存草稿').click()
      await page.getByText('请求失败，请检查连接并重试。').waitFor()
      assert.equal(await notes.inputValue(), rawMessage)
      await page.unroute(endpoint)
      const saved = page.waitForResponse(r => r.url() === endpoint && r.request().method() === 'POST')
      await button('保存草稿').click()
      const response = await saved
      assert.equal(response.status(), 200)
      assert.match(response.headers()['cache-control'], /no-store/)
      const draft = await response.json()
      assert.deepEqual(draft, committed)
      id = draft.draftId
      assert.equal(draft.rawMessage, rawMessage)
      await page.getByText('已保存草稿 · 第 1 版').waitFor()
      await page.reload()
      await page.locator('.draft-row').filter({ hasText: tag }).click()
      await page.getByText('已保存草稿 · 第 1 版').waitFor()
      assert.equal(await notes.inputValue(), rawMessage)
      assert.equal(await page.getByLabel(/下一步/).inputValue(), '周五电话回访')
      await notes.fill(rawMessage + '（已补充）')
      await button('保存草稿').click()
      await page.getByText('已保存草稿 · 第 2 版').waitFor()
      for (const width of [1440, 768, 390, 320]) {
        await page.setViewportSize({ width, height: 920 })
        assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
        if (process.env.CAPTURE_DIR) await page.screenshot({
          path: process.env.CAPTURE_DIR + '/feedback-' + width + '.png', fullPage: true,
        })
      }
      await page.setViewportSize({ width: 1280, height: 850 })
    } else {
      assert.equal(await page.getByText(new RegExp(tag)).count(), 0)
      if (sales) {
        assert.equal(await notes.inputValue(), '')
        assert.equal(await page.locator('option[value="CUST-7F3A"]').count(), 0)
      } else assert.equal(await notes.count(), 0)
    }
    // Use the caller's real session to verify direct API access and simultaneous retries.
    const refresh = page.waitForRequest(r => r.url().endsWith('/api/v1/auth/me'))
    await page.reload()
    const authorization = await (await refresh).headerValue('authorization')
    const request = page.request
    const detail = await request.get(endpoint + '/' + id, { headers: { authorization } })
    assert.equal(detail.status(), user === 'sales-a' ? 200 : sales ? 404 : 403)
    const post = (data, key = crypto.randomUUID()) => request.post(endpoint, {
      headers: { authorization, 'Idempotency-Key': key }, data,
    })
    if (user === 'sales-a') {
      assert.equal((await post({ rawMessage, state: 'PUBLISHED' })).status(), 400)
      assert.equal((await post({ rawMessage, draftId: id, baseVersion: 1 })).status(), 409)
      const key = crypto.randomUUID()
      const data = { rawMessage, draftId: id, baseVersion: 2 }
      const parallel = await Promise.all(Array.from({ length: 5 }, () => post(data, key)))
      for (const result of parallel) {
        assert.equal(result.status(), 200)
        assert.equal((await result.json()).version, 3)
      }
      assert.equal((await post({ ...data, rawMessage: '不同原文' }, key)).status(), 409)
      await page.getByText('快速录入').waitFor()
      await page.locator('.draft-row').filter({ hasText: tag }).click()
      await page.getByText('已保存草稿 · 第 3 版').waitFor()
      await page.route(endpoint, route => route.fulfill({ status: 403 }))
      await button('刷新草稿').click()
      await page.getByText('无法使用私人草稿').waitFor()
      assert.equal(await notes.count(), 0)
      assert.equal(await page.locator('.draft-row').count(), 0)
      await page.unroute(endpoint)
    } else if (sales) {
      assert.equal((await post({ rawMessage, customerRef: 'CUST-7F3A' })).status(), 400)
      assert.equal((await post({ rawMessage, draftId: id, baseVersion: 3 })).status(), 404)
    } else assert.equal((await post({ rawMessage })).status(), 403)
    assert.equal(await page.evaluate(value => [localStorage, sessionStorage].some(store =>
      Object.values(store).some(text => text.includes(value))), tag), false)
    await button('退出登录').click()
    await button('使用企业账号登录').waitFor()
    console.log(user + ': feedback workspace and API permissions passed')
  }
  assert.deepEqual(errors, [])
} catch (error) {
  console.error(error.message.split('\n').slice(0, 5).join('\n').replace(/\?\S+/g, '?[redacted]'))
  process.exitCode = 1
} finally {
  await browser.close()
}
