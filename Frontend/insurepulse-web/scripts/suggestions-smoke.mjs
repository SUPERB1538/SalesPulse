// Render the real feedback page in memory. No Vite, API, identity or model server is started.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { build } from 'vite'
import react from '@vitejs/plugin-react'
import { chromium } from 'playwright-core'

const fixture = JSON.parse(readFileSync('../../Backend/contracts/feedback-suggestion.json', 'utf8'))
const draft = { ...fixture.note, draftId: 'test-draft', version: 1 }
const entry = resolve('src/offline-suggestions-entry.tsx')
const output = await build({
  configFile: false, logLevel: 'error',
  plugins: [{
    name: 'offline-feedback-fixture',
    enforce: 'pre',
    resolveId(id) { if (id === entry) return entry },
    load(id) {
      if (id === entry) return `
        import {createRoot} from 'react-dom/client'
        import {QueryClient, QueryClientProvider} from '@tanstack/react-query'
        import './style.css'
        import './workspace.css'
        import Feedback from './FeedbackPage'
        createRoot(document.getElementById('root')).render(
          <QueryClientProvider client={new QueryClient()}><main className="shell">
            <Feedback account="fixture"/>
          </main></QueryClientProvider>
        )
      `
      if (id.endsWith('/src/session.ts')) return `
        export class ApiError extends Error { constructor(status) { super(); this.status = status } }
        export async function api(path, options) {
          const result = await fetch(path, options)
          if (!result.ok) throw new ApiError(result.status)
          return result
        }
        export async function read(path, signal) { return (await api(path, {signal})).json() }
      `
    },
  }, react()],
  build: { write: false, rollupOptions: { input: entry } },
})
const assets = output.output
const script = assets.find(asset => asset.type === 'chunk' && asset.isEntry).code
const styles = assets.filter(asset => asset.fileName.endsWith('.css')).map(asset => asset.source).join('\n')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
try {
  const page = await browser.newPage()
  page.setDefaultTimeout(5000)
  const errors = []
  const calls = []
  const revisions = []
  const submissions = []
  const suggestionId = '517c09a8-b100-40a0-b001-000000000010'
  let status = 200
  page.on('pageerror', error => errors.push(error.message))
  await page.route('**/*', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const drafts = '/api/v1/feedback/drafts'
    if (path === '/') return route.fulfill({contentType:'text/html',body:'<div id="root"></div>'})
    if (path === '/api/v1/feedback') return route.fulfill({ json: revisions.slice(0, 1) })
    if (path === '/api/v1/feedback/test-draft/revisions') return route.fulfill({ json: revisions })
    if (path === drafts + '/test-draft/versions/1/publish' || path === '/api/v1/feedback/test-draft/revisions/1/revise') {
      const command = request.postDataJSON()
      submissions.push({ key: request.headers()['idempotency-key'], command })
      if (submissions.length === 1) return route.fulfill({status:503, json:{}})
      const revision = { ...command, id: draft.draftId, revision: revisions.length + 1,
        owner: '销售 A', rawMessage: draft.rawMessage, confirmedAt: draft.savedAt, canRevise: true }
      revision.indexState = 'PENDING'
      if (revisions.length) revisions[0].indexState = 'SUPERSEDED'
      revisions.unshift(revision)
      return route.fulfill({json:revision})
    }
    if (path === drafts) return route.fulfill({ json: { customerRefs: [], recent: [{ ...draft, preview: '演示草稿' }] } })
    if (path === drafts + '/test-draft') return route.fulfill({ json: draft })
    if (path === drafts + '/test-draft/versions/1/suggestions') {
      calls.push([request.method(), request.postData()])
      return route.fulfill({ status, json: status === 200 ? { ...fixture.suggestion, suggestionId } : {} })
    }
    errors.push('Unexpected request ' + path)
    await route.abort()
  })
  await page.goto('https://offline.invalid/')
  await page.addStyleTag({ content: styles })
  await page.addScriptTag({ type:'module', content: script })
  const open = page.getByText('演示草稿')
  const generate = page.getByRole('button', { name: '生成建议' })
  const original = page.locator('#progress')
  await open.click()
  await generate.click()
  await page.getByText('需求已确认', {exact:true}).waitFor()
  assert.equal(await original.inputValue(), draft.rawMessage)
  assert.equal(await page.getByText('待确认', {exact:true}).count(), 3)
  assert.deepEqual(calls, [['POST', null]])
  for (const width of [1440, 768, 390, 320]) {
    await page.setViewportSize({width,height:920})
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  }
  const button = name => page.getByRole('button', { name, exact: true })
  await button('核对建议').click()
  const dialog = page.getByRole('dialog')
  const submit = button('确认并发布')
  assert.ok(await submit.isDisabled())
  assert.equal(await dialog.locator('[name=due]').inputValue(), '2027-01-27T14:30')
  await dialog.getByRole('checkbox').check()
  await dialog.getByLabel('摘要').fill('人工修正摘要')
  assert.ok(await submit.isDisabled())
  await dialog.getByLabel('意向等级').selectOption('B')
  await dialog.getByRole('checkbox').check()
  assert.ok(await dialog.evaluate(node => node.scrollWidth <= node.clientWidth))
  await submit.click()
  await dialog.getByText(/可直接重试/).waitFor()
  await submit.click()
  await page.getByText('人工修正摘要', { exact: true }).waitFor()
  assert.ok(submissions[0].key)
  assert.deepEqual(submissions[0], submissions[1])
  assert.equal(revisions[0].confirmed, true)
  assert.equal(revisions[0].intentLevel, 'B')
  assert.equal(revisions[0].suggestionId, suggestionId)
  assert.equal(revisions[0].nextActionDueAt, '2027-01-27T14:30:00+08:00')
  assert.ok(!('rawMessage' in submissions[0].command))
  await page.getByText('等待索引', { exact: true }).waitFor()
  revisions[0].indexState = 'INDEXING'
  await page.getByText('索引中', { exact: true }).waitFor()
  for (const [state, label] of [['RETRYING', '等待重试'], ['FAILED', '暂不可检索'], ['READY', '可检索']]) {
    revisions[0].indexState = state
    await button('刷新反馈').click()
    await page.getByText(label, { exact: true }).waitFor()
  }
  for (const width of [1440, 768, 390, 320]) {
    await page.setViewportSize({width,height:920})
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  }
  await button('更正反馈').click()
  await dialog.getByLabel('摘要').fill('再次核对后的摘要')
  await dialog.getByRole('checkbox').check()
  await button('确认更正').click()
  await page.getByText('再次核对后的摘要', { exact: true }).waitFor()
  await button('修订历史').click()
  await page.locator('.revision-list').getByText('人工修正摘要').waitFor()
  await page.getByText('已被更正版替代').waitFor()
  assert.equal(revisions.length, 2)
  assert.equal(submissions[2].command.suggestionId, undefined)
  await button('私人草稿').click()
  await open.click()
  await button('手动核对').click()
  assert.equal(await dialog.getByLabel('摘要').inputValue(), draft.rawMessage)
  await button('关闭核对').click()
  await original.fill('编辑中的进展')
  await page.getByRole('region', { name:'跟进建议' }).waitFor({ state:'detached' })
  page.once('dialog', dialog => dialog.accept())
  await open.click()
  for (const [code, message] of [[422,'疑似敏感信息'], [409,'当前版本已不可用'], [503,'建议服务暂不可用']]) {
    status = code
    await generate.click()
    await page.getByText(new RegExp(message)).waitFor()
    assert.equal(await original.inputValue(), draft.rawMessage)
  }
  status = 403
  await generate.click()
  await page.getByText('无法使用私人草稿').waitFor()
  assert.equal(await original.count(), 0)
  assert.deepEqual(errors, [])
  console.log('Offline review, publication retry, corrections, history, version binding, revocation and four widths passed.')
} finally {
  await browser.close()
}
