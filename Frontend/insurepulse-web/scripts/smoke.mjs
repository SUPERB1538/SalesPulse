import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'

const baseURL = 'http://127.0.0.1:' + (process.env.WEB_PORT || '5173')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const issues = []
try {
  const page = await browser.newPage({ baseURL, viewport: { width: 1440, height: 960 } })
  page.setDefaultTimeout(20000)
  page.on('pageerror', error => issues.push(error.message))
  page.on('request', request => {
    if (['fetch', 'xhr'].includes(request.resourceType()) && new URL(request.url()).origin !== baseURL) {
      issues.push('Unexpected cross-origin request: ' + request.url())
    }
  })
  const endpoint = '/api/v1/system/health'
  const response = page.waitForResponse(res => res.url() === baseURL + endpoint)
  await page.goto('/monitor')
  const live = await response
  assert.equal(live.status(), 200)
  const report = await live.json()
  assert.equal(report.api.status, 'UP')
  assert.equal(report.ai.status, 'UP')
  await page.getByText('所有服务运行正常').waitFor()
  const refresh = page.getByRole('button', { name: '立即检查' })
  await page.getByRole('switch').click()
  await refresh.click()
  await page.locator('tbody tr').nth(1).waitFor()
  assert.equal(await page.locator('.card .badge.UP').count(), 3)
  await page.getByRole('button', { name: 'AI 服务详情' }).click()
  await page.getByRole('dialog').getByText('GET /health/readiness').waitFor()
  await page.keyboard.press('Escape')
  await page.getByRole('link', { name: '全部记录' }).click()
  await page.waitForURL('**/history')
  assert.ok(await page.locator('tbody tr').count() >= 2)
  await page.getByRole('link', { name: '服务监控' }).click()
  await page.getByText('所有服务运行正常').waitFor()
  await page.getByRole('switch').click()
  await page.evaluate(() => document.fonts.ready)
  for (const width of [1440, 1024, 768, 390, 320]) {
    await page.setViewportSize({ width, height: 950 })
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
      'Horizontal overflow at ' + width)
    if (process.env.CAPTURE_DIR && [1440, 390].includes(width)) {
      await page.screenshot({ path: process.env.CAPTURE_DIR + '/web-' + width + '.png', fullPage: true, animations: 'disabled' })
    }
  }
  // The real happy path above is followed by an isolated browser-only 503 fixture.
  await page.route('**' + endpoint, route => route.fulfill({
    status: 503, json: { api: report.api, ai: { status: 'UNREACHABLE', latencyMs: 1 } },
  }))
  await refresh.click()
  await page.getByText('部分服务需要检查').waitFor()
  assert.equal(await page.locator('.card .badge.UP').count(), 2)
  await page.unroute('**' + endpoint)
  await refresh.click()
  await page.getByText('所有服务运行正常').waitFor()
  assert.deepEqual(issues, [])
  console.log('Chrome: live 3/3, refresh, details, history, five viewport sizes, 503 and recovery passed.')
} finally {
  await browser.close()
}
