import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { chromium } from 'playwright-core'
import { credentials, issuer, web } from '../../../Deploy/config/local-oidc.mjs'

const users = [
  ['sales-a', '销售 A', '销售顾问', 'A0', ['家庭保障需求回访']],
  ['sales-b', '销售 B', '销售顾问', 'A0', ['续保资料确认']],
  ['lead-c', '主管 C', '团队主管', 'A1', ['家庭保障需求回访', '续保资料确认']],
  ['admin-d', '管理员 D', '系统管理员', '无客户明细权限', []],
]
const passwords = JSON.parse(readFileSync(credentials, 'utf8'))
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const capture = async (page, name) => {
  if (process.env.CAPTURE_DIR) {
    await page.screenshot({ path: process.env.CAPTURE_DIR + '/' + name + '.png', fullPage: true })
  }
}
try {
  const context = await browser.newContext({ baseURL: web })
  const page = await context.newPage()
  const errors = []
  page.on('pageerror', error => errors.push(error.name))
  page.setDefaultTimeout(10000)
  const login = page.getByRole('button', { name: '使用企业账号登录' })
  await page.goto('/')
  await login.waitFor()
  await capture(page, 'login')
  // Reuse one browser context to catch stale data or an SSO session surviving logout.
  for (const [username, name, role, scope, titles] of users) {
    await login.click()
    await page.locator('#username').waitFor()
    assert.ok(page.url().startsWith(issuer + '/'))
    await page.locator('#username').fill(username)
    await page.locator('#password').fill(passwords[username])
    await page.locator('#kc-login').click()
    await page.getByRole('heading', { name: '问保脉' }).waitFor()
    assert.equal(page.url(), web + '/ask')
    await page.getByRole('link', { name: '工作台' }).click()
    const account = page.getByRole('region', { name: '当前账户' })
    await account.getByText(name, { exact: true }).waitFor()
    await account.getByText(role, { exact: true }).waitFor()
    await account.getByText(scope, { exact: true }).waitFor()
    assert.equal(page.url(), web + '/workspace')
    const rows = page.locator('.record-row')
    assert.deepEqual(await rows.locator('strong').allTextContents(), titles)
    if (!titles.length) await page.getByText('暂无可见记录').waitFor()
    for (const title of titles) {
      await rows.filter({ hasText: title }).click()
      const dialog = page.getByRole('dialog')
      await dialog.getByText(title).waitFor()
      await dialog.getByText(/客户/).waitFor()
      await page.keyboard.press('Escape')
      await dialog.waitFor({ state: 'hidden' })
    }
    if (username === 'sales-a') {
      // Simulate a revoked account after a successful login, then restore the real API.
      const path = '**/api/v1/auth/me'
      await page.route(path, route => route.fulfill({ status: 403 }))
      await page.getByRole('button', { name: '刷新' }).click()
      await page.getByText('账户暂不可用').waitFor()
      assert.equal(await rows.count(), 0)
      assert.equal(await account.count(), 0)
      await page.unroute(path)
      await page.getByRole('button', { name: '重新加载' }).click()
      await account.getByText(name, { exact: true }).waitFor()
    }
    let sibling
    if (username === 'lead-c') {
      await page.mouse.click(5, 5)
      for (const width of [1440, 768, 390, 320]) {
        await page.setViewportSize({ width, height: 850 })
        assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
        await capture(page, 'workspace-' + width)
      }
      await page.reload()
      await account.getByText(name, { exact: true }).waitFor()
      assert.deepEqual(await rows.locator('strong').allTextContents(), titles)
      await page.getByRole('link', { name: '服务监控' }).click()
      await page.getByRole('link', { name: '工作台' }).click()
      await account.getByText(name, { exact: true }).waitFor()
      sibling = await page.context().newPage()
      sibling.setDefaultTimeout(10000)
      await sibling.goto(web + '/workspace')
      await sibling.getByRole('button', { name: '使用企业账号登录' }).click()
      await sibling.getByText(name, { exact: true }).waitFor()
    }
    assert.equal(await page.evaluate(() => [localStorage, sessionStorage].some(store =>
      Object.values(store).some(value => /eyJ[\w-]+\.[\w-]+\./.test(value)))), false)
    await page.getByRole('button', { name: '退出登录' }).click()
    await login.waitFor()
    if (sibling) {
      await sibling.getByRole('button', { name: '使用企业账号登录' }).waitFor()
      assert.equal(await sibling.locator('.record-row').count(), 0)
      await sibling.close()
    }
    assert.equal(await rows.count(), 0)
    console.log(username + ': React login, scope, ' + titles.length + ' records, logout passed.')
  }
  assert.deepEqual(errors, [])
} catch (error) {
  console.error(error.message.split('\n').slice(0, 4).join('\n').replace(/\?\S+/g, '?[redacted]'))
  process.exitCode = 1
} finally {
  await browser.close()
}
