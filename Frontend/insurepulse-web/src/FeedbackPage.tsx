import { useEffect, useRef, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { CheckCircle2, FilePenLine, LockKeyhole, NotebookPen, Plus, RefreshCw, Save } from 'lucide-react'
import { api, ApiError, read } from './session'
import { draftTime, products, resumeDraft, validateDraft, type Draft, type DraftInput, type DraftWorkspace } from './feedback'
import { SuggestionPanel } from './SuggestionPanel'
import { Publications } from './Publication'
import './feedback.css'

const endpoint = '/api/v1/feedback/drafts'
const empty: DraftInput = { rawMessage: '' }

export default function Feedback({ account }: { account: string }) {
  const list = useQuery({
    queryKey: ['drafts', account], queryFn: ({ signal }) => read<DraftWorkspace>(endpoint, signal),
    retry: false, gcTime: 0, refetchInterval: 30000,
  })
  const [published, showPublished] = useState(false)
  const [notice, setNotice] = useState('')
  const [input, setInput] = useState(empty)
  const [dirty, setDirty] = useState(false)
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const [denied, setDenied] = useState(false)
  const key = useRef<string | undefined>(undefined)
  const form = useRef<HTMLFormElement>(null)

  useEffect(() => {
    if (!dirty) return
    function warn(event: BeforeUnloadEvent) { event.preventDefault() }
    function leave(event: MouseEvent) {
      if (event.target instanceof Element && event.target.closest('a[href]') &&
          !window.confirm('离开将丢失未保存的改动，确定离开吗？')) event.preventDefault()
    }
    window.addEventListener('beforeunload', warn)
    document.addEventListener('click', leave, true)
    return () => {
      window.removeEventListener('beforeunload', warn)
      document.removeEventListener('click', leave, true)
    }
  }, [dirty])

  function edit(fields: Partial<DraftInput>) {
    setInput({ ...input, ...fields })
    setError('')
    setDirty(true)
    key.current = undefined
  }

  function reset(draft?: Draft) {
    setInput(draft ? resumeDraft(draft) : empty)
    setDirty(false)
    setError('')
    key.current = undefined
  }

  const forbidden = list.error instanceof ApiError && [401, 403].includes(list.error.status)
  useEffect(() => {
    if (forbidden) reset()
  }, [forbidden])

  function failure(reason: unknown) {
    const status = reason instanceof ApiError ? reason.status : 0
    if (status === 401 || status === 403) {
      reset()
      setDenied(true)
      return
    }
    setError(status === 409 ? '保存冲突，当前输入已保留。请复制改动后重新打开最新草稿。' :
      status === 404 ? '草稿已不可用，请刷新列表。' :
      status === 400 ? '请检查客户引用和输入内容。' : '请求失败，请检查连接并重试。')
  }

  async function open(id?: string) {
    if (pending || (dirty && !window.confirm('放弃当前未保存的改动吗？'))) return
    setPending(true)
    try {
      reset(id ? await (await api(endpoint + '/' + id)).json() : undefined)
      form.current?.scrollIntoView({ block: 'nearest' })
    } catch (reason) { failure(reason) }
    finally { setPending(false) }
  }

  async function save() {
    if (pending || !dirty) return
    const problem = validateDraft(input)
    if (problem) return setError(problem)
    setPending(true)
    key.current ??= crypto.randomUUID()
    try {
      const response = await api(endpoint, {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key.current },
        body: JSON.stringify(input),
      })
      reset(await response.json())
      void list.refetch()
    } catch (reason) { failure(reason) }
    finally { setPending(false) }
  }

  const tabs = <div className="feedback-tabs" role="group" aria-label="反馈视图">
    <button aria-pressed={!published} onClick={() => showPublished(false)}>私人草稿</button>
    <button aria-pressed={published} onClick={() => { setNotice(''); showPublished(true) }}>已发布</button>
  </div>
  if (published) return <div className="feedback">{tabs}<Publications account={account} notice={notice}/></div>
  if (denied || forbidden) return <>{tabs} <section className="notice"><LockKeyhole/>
    <h2>无法使用私人草稿</h2><p>请确认登录状态和销售录入权限。主管也无法查看下属草稿。</p>
  </section></>
  if (!list.data && !list.error) return <p role="status">正在读取草稿…</p>
  const length = [...input.rawMessage].length
  const latest = list.data?.recent.find(row => row.draftId === input.draftId)
  const outdated = latest && input.baseVersion && latest.version > input.baseVersion
  return <div className="feedback">
    {tabs}
    <div className="title-row"><div><h1>销售反馈</h1><p>记录客户跟进，保存后可继续编辑。</p></div>
      <button className="new-draft" disabled={pending} onClick={() => open()}><Plus size={17}/>新建草稿</button>
    </div>
    <div className="draft-grid">
      <form ref={form} autoComplete="off" onSubmit={event => { event.preventDefault(); void save() }}>
        <div className="draft-heading">
          <h2><NotebookPen/>{input.draftId ? '编辑跟进' : '快速录入'}</h2>
          <span><LockKeyhole size={14}/>仅本人可见</span>
        </div>
        <fieldset disabled={pending || !list.data}>
          <div className="draft-fields">
            <label>客户引用<select value={input.customerRef ?? ''}
              onChange={e => edit({ customerRef: e.target.value || undefined })}>
              <option value="">未关联</option>
              {list.data?.customerRefs.map(ref => <option key={ref}>{ref}</option>)}
            </select></label>
            <label>跟进产品<select value={input.productCode ?? ''}
              onChange={e => edit({ productCode: e.target.value as DraftInput['productCode'] || undefined })}>
              <option value="">未关联</option>
              {Object.entries(products).map(([code, name]) => <option key={code} value={code}>{name}</option>)}
            </select></label>
          </div>
          <label htmlFor="progress">跟进进展 <b>*</b></label>
          <textarea id="progress" aria-required="true" rows={6} value={input.rawMessage}
            placeholder="例如，客户想进一步了解重疾险的保障范围，约好周五再沟通。"
            onChange={e => edit({ rawMessage: e.target.value })}/>
          <div className="draft-tip">请勿填写姓名、电话或证件号码。<span className={length > 4000 ? 'over' : ''}>{length} / 4000</span></div>
          <label>下一步 <small>选填</small>
            <input value={input.nextAction ?? ''} placeholder="例如，周五回访并说明保障范围"
              onChange={e => edit({ nextAction: e.target.value || undefined })}/></label>
        </fieldset>
        {error && <p role="alert">{error}</p>}
        <div className="draft-actions">
          <span role="status">{dirty ? '有未保存的改动' : input.draftId ?
            <><CheckCircle2 size={16}/>已保存草稿 · 第 {input.baseVersion} 版</> : '草稿不会发布或进入检索'}</span>
          <button disabled={!dirty || pending || !list.data} type="submit"><Save size={17}/>保存草稿</button>
        </div>
        {outdated ? <p role="alert">此草稿有更新版本，请重新打开。</p> :
          !dirty && !pending && !list.error && input.draftId && input.baseVersion &&
            <SuggestionPanel key={input.draftId + ':' + input.baseVersion}
              id={input.draftId} version={input.baseVersion} source={input} onDenied={failure}
              saved={() => {
                reset()
                setNotice('反馈已发布，等待索引。')
                showPublished(true)
                void list.refetch()
              }}/>}
      </form>
      <aside aria-label="最近草稿">
        <div className="draft-heading"><h2>最近草稿</h2>
          <button className="reload" onClick={() => list.refetch()} disabled={list.isFetching} aria-label="刷新草稿">
            <RefreshCw size={16}/></button></div>
        {list.error ? <p role="alert">无法读取草稿，请刷新重试。</p> :
          !list.data?.recent.length ? <div className="empty"><FilePenLine size={32}/><h3>暂无草稿</h3>
            <p>保存后，可在这里继续编辑。</p></div> :
          list.data.recent.map(row => <button key={row.draftId} className="draft-row" disabled={pending}
            aria-current={input.draftId === row.draftId} onClick={() => open(row.draftId)}>
            <strong>{row.customerRef || '未关联客户'}<time>{draftTime.format(new Date(row.savedAt))}</time></strong>
            <span>{row.preview}</span>
          </button>)}
      </aside>
    </div>
  </div>
}
