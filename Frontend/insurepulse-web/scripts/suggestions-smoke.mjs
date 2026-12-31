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
  let status = 200
  page.on('pageerror', error => errors.push(error.message))
  await page.route('**/*', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const drafts = '/api/v1/feedback/drafts'
    if (path === '/') return route.fulfill({contentType:'text/html',body:'<div id="root"></div>'})
    if (path === drafts) return route.fulfill({ json: { customerRefs: [], recent: [{ ...draft, preview: '演示草稿' }] } })
    if (path === drafts + '/test-draft') return route.fulfill({ json: draft })
    if (path === drafts + '/test-draft/versions/1/suggestions') {
      calls.push([request.method(), request.postData()])
      return route.fulfill({ status, json: status === 200 ? fixture.suggestion : {} })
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
  console.log('Offline suggestion preview, version binding, original text, error states, revocation and four widths passed.')
} finally {
  await browser.close()
}
