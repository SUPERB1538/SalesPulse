import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { chromium } from 'playwright-core'
import { credentials, issuer, web } from '../../../Deploy/config/local-oidc.mjs'
import { fixture } from './release-smoke.mjs'

const passwords = JSON.parse(readFileSync(credentials, 'utf8'))
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const filename = '产品说明书（脱敏）.txt'
const original = Buffer.from('脱敏产品说明书。保障期限为一年，合同到期后可申请续保。')
const errors = []
const button = (page, name) => page.getByRole('button', { name, exact: true })
const action = async (page, name) => {
  await button(page, name).click()
  const changed = page.waitForResponse(r => r.url().endsWith('/release'))
  await button(page, '确认' + name).click()
  assert.equal((await changed).status(), 204)
}
async function login(username) {
  const page = await browser.newPage({ baseURL: web })
  page.on('pageerror', error => errors.push(error.name))
  page.setDefaultTimeout(30000)
  await page.goto('/')
  await button(page, '使用企业账号登录').click()
  await page.locator('#username').waitFor()
  assert.ok(page.url().startsWith(issuer + '/'))
  await page.locator('#username').fill(username)
  await page.locator('#password').fill(passwords[username])
  const profile = page.waitForResponse(r => r.url().endsWith('/api/v1/auth/me'))
  await page.locator('#kc-login').click()
  const account = await (await profile).json()
  await page.getByRole('link', { name: '部门知识库' }).click()
  return { page, account }
}
async function capture(page, name) {
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  if (process.env.CAPTURE_DIR) {
    await page.screenshot({ path: process.env.CAPTURE_DIR + '/library-' + name + '.png' })
  }
}

try {
  const { page: lead, account } = await login('lead-c')
  await button(lead, '上传文档').waitFor()
  await lead.reload()
  await button(lead, '上传文档').waitFor()
  assert.equal(lead.url(), web + '/knowledge')
  for (const width of [1440, 768, 390, 320]) {
    await lead.setViewportSize({ width, height: 850 })
    await lead.locator('.kb-row:not(.kb-head), .kb-list .empty').first().waitFor()
    await capture(lead, width)
  }
  await lead.setViewportSize({ width: 1300, height: 900 })
  await button(lead, '上传文档').click()
  const picker = lead.getByLabel('选择文件')
  await picker.setInputFiles({ name: 'empty.txt', mimeType: 'text/plain', buffer: Buffer.alloc(0) })
  await lead.getByText('文件为空，请重新选择。').waitFor()
  assert.ok(await button(lead, '确认上传').isDisabled())
  await picker.setInputFiles({ name: filename, mimeType: 'text/plain', buffer: original })
  const uploaded = lead.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/documents'))
  await button(lead, '确认上传').click()
  const response = await uploaded
  assert.equal(response.status(), 201)
  const { documentId } = await response.json()
  const key = await response.request().headerValue('idempotency-key')
  const base = new URL(response.url()).pathname.split('/').at(-2)
  const { page: sales, account: reviewer } = await login('sales-a')
  await sales.getByText('暂无可见文档').waitFor()
  assert.equal(await button(sales, '上传文档').count(), 0)
  fixture(documentId, key, reviewer.accountId, true, true)
  try {
    await button(lead, '提交复核').waitFor({ timeout: 100000 })
    await action(lead, '提交复核')
    await button(sales, '刷新文档').click()
    await sales.locator('.kb-row').filter({ hasText: filename }).first().click()
    await button(sales, '查看待审内容').click()
    await sales.getByText(original.toString(), { exact: true }).waitFor()
    await action(sales, '复核通过')
    const live = sales.waitForResponse(async r => {
      if (!r.url().endsWith('/' + documentId + '/versions') || r.status() !== 200) return false
      return (await r.json()).some(row => row.publishedVersion === row.version)
    })
    await action(lead, '发布版本')
    await button(lead, '下载原件').waitFor()
    await capture(lead, 'published')
    const published = (await (await live).json()).filter(row => row.publishedVersion === row.version)
      .map(({ documentId, version }) => ({ documentId, version }))
    assert.deepEqual(published, [{ documentId, version: 1 }])
    await sales.getByRole('dialog').getByText('已发布', { exact: true }).waitFor()
    assert.equal(await button(sales, '下载原件').count(), 0)
    const download = lead.waitForEvent('download')
    await button(lead, '下载原件').click()
    const file = await download
    assert.equal(file.suggestedFilename(), filename)
    assert.deepEqual(readFileSync(await file.path()), original)
    console.log('React upload, review, publication and byte-identical Chinese filename download passed.')
    // Use the server's live, reviewer-authorized version. Verify both engines
    // against the same document/version/ordinal that the UI submitted.
    const result = execFileSync('uv', [
      '--directory', '../../Backend/Python/insurepulse-worker', 'run', '--locked', '--extra', 'vector',
      'python', 'tests/release_smoke.py',
    ], { input: JSON.stringify({ tenant: account.tenantId, base, published,
      expected: account.tenantId + ':' + documentId + ':1:1' }), encoding: 'utf8' })
    console.log(result.trim())
    await button(lead, '上传新版本').click()
    await lead.getByLabel('选择文件').setInputFiles({
      name: filename, mimeType: 'text/plain', buffer: Buffer.from('第二版。保障期限为两年。'),
    })
    await button(lead, '确认上传').click()
    await lead.getByRole('region', { name: '版本 2' }).waitFor()
    await lead.getByText('当前生效 V1', { exact: true }).waitFor()
    await action(lead, '撤回发布')
    await button(lead, '下载原件').waitFor({ state: 'detached' })
    await button(lead, '关闭').click()
    await lead.getByLabel('搜索文件名').fill('不会命中的文件名')
    await lead.getByText('没有匹配的文档').waitFor()
    await lead.getByLabel('搜索文件名').fill('')
    await lead.locator('.kb-row').filter({ hasText: filename }).first().click()
    await button(lead, '提交复核').waitFor({ timeout: 100000 })
    await action(lead, '提交复核')
    await sales.getByRole('region', { name: '版本 2' }).waitFor()
    await button(sales, '查看待审内容').click()
    await action(sales, '拒绝发布')
    await lead.getByRole('dialog').getByText('复核未通过').waitFor()
    await button(lead, '关闭').click()
  } finally {
    fixture(documentId, key, reviewer.accountId, false, true)
  }
  await button(sales, '关闭').click()
  await button(sales, '刷新文档').click()
  await sales.getByText('暂无可见文档').waitFor()
  for (const name of ['sales-b', 'admin-d']) {
    const { page } = await login(name)
    await page.getByText('暂无可访问的知识库').waitFor()
    assert.equal(await button(page, '上传文档').count(), 0)
    await button(page, '退出登录').click()
    await button(page, '使用企业账号登录').waitFor()
  }
  for (const page of [lead, sales]) {
    await button(page, '退出登录').click()
    await button(page, '使用企业账号登录').waitFor()
  }
  assert.deepEqual(errors, [])
  console.log('Four accounts, responsive layouts, revision, withdrawal, rejection and removal of the test grant passed.')
} catch (error) {
  console.error(error.message.split('\n').slice(0, 6).join('\n').replace(/\?\S+/g, '?[redacted]'))
  process.exitCode = 1
} finally {
  await browser.close()
}
