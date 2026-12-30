import { useEffect, useRef, useState, type ReactNode } from 'react'
import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query'
import { ChevronRight, CloudUpload, Download, FileText, FolderLock, History, LibraryBig,
  RefreshCw, Search, ShieldCheck, X } from 'lucide-react'
import { api, ApiError, read } from './session'
import { actionNames, actions, sizeLabel, stage, validateFile,
  type Action, type Library, type Passage, type Version } from './knowledge'
import './knowledge.css'

const root = '/api/v1/knowledge-bases'
const options = { gcTime: 0, retry: false, refetchInterval: 10000 } as const
const stamp = (date: string) => new Date(date).toLocaleString('zh-CN', {
  year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
})

function message(error: unknown) {
  const errors: Record<number, string> = {
    400: '请检查文件名、内容或提交参数。', 401: '登录已过期，请重新登录。',
    403: '操作未获授权，请刷新页面。', 404: '文档已失效或当前账户没有访问权限。',
    409: '版本或状态已变化，请刷新后重试。', 413: '单个文件不能超过 10 MiB。',
    415: '文件格式或内容不符合要求，请检查原件。', 503: '存储或文件校验失败，请稍后重试。',
  }
  return (error instanceof ApiError && errors[error.status]) || '请求未完成，请检查网络后重试。'
}

function Modal({ title, close, children, busy }: {
  title: string, close: () => void, children: ReactNode, busy?: boolean
}) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => { ref.current?.showModal() }, [])
  return <dialog className="kb-modal" ref={ref} aria-label={title} onCancel={event => {
    event.preventDefault()
    if (!busy) close()
  }} onClick={e => { if (!busy && e.target === e.currentTarget) close() }}>
    <article>
      <div className="section-heading"><h2>{title}</h2>
        <button className="close" aria-label="关闭" disabled={busy} onClick={close}><X size={20}/></button>
      </div>
      {children}
    </article>
  </dialog>
}

function Upload({ url, previous, done, close }: {
  url: string, previous?: Version, done: (row: Version) => void, close: () => void
}) {
  const [upload, setUpload] = useState<{ file: File, key: string }>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const choose = (file?: File) => {
    const issue = file ? validateFile(file) : ''
    setError(issue || '')
    setUpload(file && !issue ? { file, key: crypto.randomUUID() } : undefined)
  }
  async function send() {
    if (!upload || busy) return
    setBusy(true)
    setError('')
    const body = new FormData()
    body.append('file', upload.file)
    try {
      const response = await api(url, { method: 'POST', body, headers: { 'Idempotency-Key': upload.key } })
      done(await response.json())
    } catch (e) { setError(message(e)) } finally { setBusy(false) }
  }
  return <Modal title={previous ? '上传新版本' : '上传文档'} busy={busy} close={close}>
    {previous && <p>为「{previous.filename}」追加版本。当前发布版在新版发布前继续生效。</p>}
    <label className="kb-drop" onDragOver={e => e.preventDefault()} onDrop={e => {
      e.preventDefault()
      if (busy) return
      if (e.dataTransfer.files.length === 1) choose(e.dataTransfer.files[0])
      else { choose(); setError('请每次选择一个文件。') }
    }}>
      <input type="file" aria-label="选择文件" accept=".txt,.docx,.pdf" disabled={busy}
        onChange={e => { choose(e.target.files?.[0]); e.target.value = '' }}/>
      <CloudUpload size={32}/>
      <strong>{upload ? upload.file.name : '点击选择文件，或拖放到此处'}</strong>
      <small>{upload ? sizeLabel(upload.file.size) + ' · 点击更换' : 'PDF、DOCX 或 UTF-8 TXT，最大 10 MiB'}</small>
    </label>
    <p className="tip">请只上传已脱敏的部门资料。完成安全扫描、索引和独立复核后才能发布。</p>
    {error && <p role="alert">{error}</p>}
    <div className="kb-actions">
      <button disabled={busy} onClick={close}>取消</button>
      <button className="kb-primary" disabled={busy || !upload} onClick={send}>{busy ? '上传中…' : '确认上传'}</button>
    </div>
  </Modal>
}

function Status({ row }: { row: Version }) {
  return <span className="kb-status" data-state={row.releaseState}>{stage(row)}</span>
}

function Preview({ path, decide }: { path: string, decide: (action: Action) => void }) {
  const result = useInfiniteQuery({
    ...options, queryKey: ['kb', path, 'review'], initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => read<Passage[]>(path + '/review?after=' + pageParam, signal),
    getNextPageParam: (page, pages) => page.length === 50 ? pages.length * 50 : undefined,
  })
  if (result.error) return <p role="alert">{message(result.error)}</p>
  if (!result.data) return <p>正在读取待审内容…</p>
  const chunks = result.data.pages.flat()
  return <div className="kb-preview">
    {chunks.map((p, i) => <div key={p.chunkId}>
      <small>{p.page && '第 ' + p.page + ' 页 · '}片段 {i + 1}</small><p>{p.body}</p>
    </div>)}
    {result.hasNextPage ? <button onClick={() => result.fetchNextPage()} disabled={result.isFetching}>继续读取</button> :
      chunks.length > 0 && <div className="kb-actions">
        <button onClick={() => decide('REJECT')}>拒绝发布</button>
        <button className="kb-primary" onClick={() => decide('APPROVE')}>复核通过</button>
      </div>}
  </div>
}

function Versions({ url, close, append }: {
  url: string, close: () => void, append: (row: Version) => void
}) {
  const client = useQueryClient()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [preview, setPreview] = useState<number>()
  const [pending, setPending] = useState<{ number: number, action: Action, key: string }>()
  const result = useInfiniteQuery({
    ...options, refetchInterval: 3000, queryKey: ['kb', url], initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => read<Version[]>(url + (pageParam ? '?before=' + pageParam : ''), signal),
    getNextPageParam: page => page.length === 50 ? page.at(-1)?.version : undefined,
  })
  async function run(task: () => Promise<void>) {
    if (busy) return
    setBusy(true)
    setError('')
    try { await task() } catch (e) { setError(message(e)) } finally {
      await client.invalidateQueries({ queryKey: ['kb'] })
      setBusy(false)
    }
  }
  function confirm(number: number, action: Action) {
    setError('')
    setPending({ number, action, key: crypto.randomUUID() })
  }
  function change() {
    if (!pending) return
    run(async () => {
      await api(url + '/' + pending.number + '/release', {
        method: 'POST', body: JSON.stringify({ action: pending.action }),
        headers: { 'Idempotency-Key': pending.key, 'Content-Type': 'application/json' },
      })
      setPending(undefined)
      setPreview(undefined)
    })
  }
  function download(row: Version) {
    run(async () => {
      const response = await api(url + '/' + row.version + '/download')
      const blob = await response.blob()
      if (blob.size !== row.sizeBytes || blob.type !== 'application/octet-stream') throw new Error()
      const link = document.createElement('a')
      link.href = URL.createObjectURL(blob)
      link.download = row.filename
      link.click()
      setTimeout(() => URL.revokeObjectURL(link.href), 1000)
    })
  }
  const rows = result.error ? [] : result.data?.pages.flat() ?? []
  const current = rows[0]
  return <Modal title="版本管理" busy={busy} close={close}>
    {result.error ? <p role="alert">{message(result.error)}</p> : !current ? <p>正在读取版本…</p> :
      <>
        <div className="kb-summary"><div><strong>{current.filename}</strong>
          <small>{current.publishedVersion ? '当前生效 V' + current.publishedVersion : '暂无生效版本'}</small></div>
          {current.canManage && <button disabled={busy} onClick={() => append(current)}><CloudUpload size={16}/>上传新版本</button>}
        </div>
        {error && <p role="alert">{error}</p>}
        {rows.map(row => {
          const available = actions(row, row.version === current.version)
          const reviewing = preview === row.version && available.includes('APPROVE')
          return <section key={row.version} className="kb-version" aria-label={'版本 ' + row.version}>
            <div className="kb-line"><b>V{row.version}</b><Status row={row}/></div>
            <p>{row.filename}</p><small>{stamp(row.uploadedAt)} · {sizeLabel(row.sizeBytes)}</small>
            <div className="kb-actions">
              {row.canDownload && <button disabled={busy} onClick={() => download(row)}><Download size={15}/>下载原件</button>}
              {available.includes('APPROVE') && <button onClick={() => setPreview(reviewing ? undefined : row.version)}>
                {reviewing ? '收起预览' : '查看待审内容'}</button>}
              {available.filter(a => a !== 'APPROVE' && a !== 'REJECT').map(action =>
                <button key={action} disabled={busy} onClick={() => confirm(row.version, action)}>{actionNames[action]}</button>)}
            </div>
            {reviewing && <Preview path={url + '/' + row.version} decide={action => confirm(row.version, action)}/>}
            {pending?.number === row.version && available.includes(pending.action) &&
              <div className="kb-confirm">
                <strong>确认对 V{row.version} 执行「{actionNames[pending.action]}」？</strong>
                {pending.action === 'WITHDRAW' && <p>撤回后将立即停止检索、引用和下载。</p>}
                {pending.action === 'PUBLISH' && <p>此版本会立即生效，原发布版将同时停用。</p>}
                <div className="kb-actions">
                  <button disabled={busy} onClick={() => setPending(undefined)}>取消</button>
                  <button disabled={busy} className="kb-primary" onClick={change}>确认{actionNames[pending.action]}</button>
                </div>
              </div>}
          </section>
        })}
        {result.hasNextPage && <button disabled={result.isFetching} onClick={() => result.fetchNextPage()}>更早版本</button>}
      </>}
  </Modal>
}

function Documents({ library }: { library: Library }) {
  const client = useQueryClient()
  const url = root + '/' + library.id + '/documents'
  const [upload, setUpload] = useState<{ previous?: Version }>()
  const [selected, select] = useState<string>()
  const [search, setSearch] = useState('')
  const [filter, setFilter] = useState('all')
  const result = useInfiniteQuery({
    ...options, queryKey: ['kb', url], initialPageParam: '',
    queryFn: ({ pageParam, signal }) => read<Version[]>(url + (pageParam ? '?after=' + pageParam : ''), signal),
    getNextPageParam: page => page.length === 50 ? page.at(-1)?.documentId : undefined,
  })
  const rows = result.error ? [] : result.data?.pages.flat() ?? []
  const visible = rows.filter(row => row.filename.toLowerCase().includes(search.trim().toLowerCase()) &&
    (filter === 'all' || (filter === 'published' ? !!row.publishedVersion : row.releaseState === 'SUBMITTED')))
    .sort((a, b) => Date.parse(b.uploadedAt) - Date.parse(a.uploadedAt))
  const history = (id: string) => url + '/' + id + '/versions'
  return <>
    <div className="title-row">
      <div><h1>{library.name}</h1><p className="kb-line"><ShieldCheck size={15}/>内部资料 · {library.canUpload ? '可上传' : '仅查看获授权的文档'}</p></div>
      {library.canUpload && <button className="kb-primary" onClick={() => setUpload({})}><CloudUpload size={18}/>上传文档</button>}
    </div>
    <section className="kb-list" aria-label="部门文件">
      <div className="kb-toolbar">
        <h2><LibraryBig size={20}/>部门文件</h2>
        <label><Search size={16}/><input type="search" aria-label="搜索文件名" placeholder="搜索已加载的文件名" value={search}
          onChange={event => setSearch(event.target.value)}/></label>
        <select aria-label="筛选文档" value={filter} onChange={event => setFilter(event.target.value)}>
          <option value="all">全部文档</option><option value="published">有生效版本</option><option value="review">待复核</option>
        </select>
        <button aria-label="刷新文档" disabled={result.isFetching} onClick={() => client.invalidateQueries({ queryKey: ['kb'] })}>
          <RefreshCw size={16} className={result.isFetching ? 'spin' : ''}/></button>
      </div>
      {result.error ? <p role="alert">{message(result.error)}</p> : result.isPending ? <p role="status">正在读取文档…</p> :
        !visible.length ? <div className="empty"><FolderLock size={32}/>
          <h3>{rows.length ? '没有匹配的文档' : '暂无可见文档'}</h3>
          <p>{rows.length ? '请调整文件名或筛选条件。' : library.canUpload ? '上传第一份脱敏资料，开始建库。' : '文档需单独授权后才能查看。'}</p></div> :
        <>
          <div className="kb-row kb-head"><span>文件名</span><span>最新版本</span><span>最新状态</span><span>上传时间</span><span>操作</span></div>
          {visible.map(row => <button key={row.documentId} className="kb-row" onClick={() => select(row.documentId)}>
            <span className="kb-file"><span className="kb-format" data-ext={row.filename.split('.').pop()?.toLowerCase()}>
              <FileText size={22}/></span><span><strong>{row.filename}</strong>
              <small>{sizeLabel(row.sizeBytes)}{row.publishedVersion && row.publishedVersion !== row.version && ' · 生效 V' + row.publishedVersion}</small></span></span>
            <span>V{row.version}</span><Status row={row}/><time>{stamp(row.uploadedAt)}</time>
            <span className="kb-line"><History size={16}/>版本管理<ChevronRight size={14}/></span>
          </button>)}
        </>}
      {result.hasNextPage && <button className="kb-more" disabled={result.isFetching} onClick={() => result.fetchNextPage()}>加载更多</button>}
    </section>
    {upload && library.canUpload && <Upload url={upload.previous ? history(upload.previous.documentId) : url}
      previous={upload.previous} close={() => setUpload(undefined)} done={row => {
        setUpload(undefined); setSearch(''); setFilter('all'); select(row.documentId)
        client.invalidateQueries({ queryKey: ['kb'] })
      }}/>}
    {selected && !result.error && <Versions key={selected} url={history(selected)} close={() => select(undefined)}
      append={previous => { select(undefined); setUpload({ previous }) }}/>}
  </>
}

export function Knowledge() {
  const result = useQuery({ ...options, queryKey: ['kb', 'libraries'], queryFn: ({ signal }) => read<Library[]>(root, signal) })
  if (result.error) return <section className="notice" role="alert"><p>{message(result.error)}</p>
    <button className="enter" onClick={() => result.refetch()}>重试</button></section>
  if (result.isPending) return <p role="status">正在读取知识库…</p>
  const library = result.data[0]
  if (!library) return <section className="notice"><FolderLock size={34}/><h2>暂无可访问的知识库</h2>
    <p>请联系部门管理员确认知识库成员授权。</p></section>
  return <div className="knowledge"><Documents key={library.id} library={library}/></div>
}
