import { useState } from 'react'
import { useInfiniteQuery, useMutation, useQuery } from '@tanstack/react-query'
import { BookOpen, FileSearch, History, LockKeyhole, MessageCircle, Plus, RefreshCw, ShieldCheck, X } from 'lucide-react'
import type { components } from './api'
import { api, ApiError, read } from './session'
import './ask.css'

type Schema = components['schemas']
type Thread = Schema['QaThread']
type Change = { key: string } & (
  { id: string, input: Schema['Bindings'] } | { input: Schema['NewThread'] }
)
const threads = '/api/v1/qa/threads'
const time = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })

async function save(change: Change): Promise<Thread> {
  const path = 'id' in change ? threads + '/' + change.id + '/bindings' : threads
  return (await api(path, {
    method: 'id' in change ? 'PUT' : 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': change.key },
    body: JSON.stringify(change.input),
  })).json()
}

function message(error: Error) {
  if (error instanceof ApiError) {
    if (error.status === 409) return '会话已在其他页面更新，请核对最新绑定。'
    if (error.status === 403 || error.status === 404) return '当前授权已变化，请重新选择会话或知识库。'
    if (error.status === 400) return '请检查标题或所选知识库。'
  }
  return '暂时无法确认保存结果，请重试。'
}

const fresh = { gcTime: 0, retry: false, refetchInterval: 30000 } as const

export default function AskPage({ profile, role }: { profile: Schema['AccountProfile'], role: string }) {
  const [selected, select] = useState<string>()
  const [creating, showForm] = useState(false)
  const [title, setTitle] = useState('')
  const account = profile.accountId
  const history = useInfiniteQuery({
    ...fresh, queryKey: ['qa-history', account], initialPageParam: '',
    queryFn: ({ pageParam, signal }) => read<Schema['QaSummary'][]>(
      threads + (pageParam ? '?before=' + pageParam : ''), signal),
    getNextPageParam: page => page.length === 20 ? page.at(-1)?.id : undefined,
  })
  const rows = history.data?.pages.flat() ?? []
  const id = selected ?? rows[0]?.id
  const detail = useQuery({
    ...fresh, queryKey: ['qa-thread', account, id], enabled: history.isSuccess,
    queryFn: async ({ signal }) => {
      if (id) {
        const thread = await read<Thread>(threads + '/' + id, signal)
        return { thread, scope: thread.scope }
      }
      return { thread: undefined, scope: await read<Schema['QaScope']>('/api/v1/me/scope', signal) }
    },
  })
  const write = useMutation({
    mutationFn: save,
    onSuccess: async (result, change) => {
      if ('id' in change) {
        await detail.refetch()
      } else {
        setTitle('')
        showForm(false)
        select(result.id)
        await history.refetch()
      }
    },
    onError: () => detail.refetch(),
  })
  const busy = write.isPending
  const failed = history.isError || detail.isError
  const { thread, scope } = failed ? {} : detail.data ?? {}
  const count = thread?.baseIds.length ?? 0
  const scopeName = scope?.scopeCode === 'A1' ? 'A1 本人及直属团队' :
    scope?.scopeCode === 'A0' ? 'A0 本人' : '无客户明细权限'
  function refresh() {
    write.reset()
    void history.refetch()
    void detail.refetch()
  }
  function openForm() {
    write.reset()
    showForm(true)
  }
  const error = write.error && <p className="qa-warning" role="alert">{message(write.error)}
    {write.variables && (!(write.error instanceof ApiError) || write.error.status >= 500) &&
      <button onClick={() => write.mutate(write.variables)} type="button">重试</button>}
  </p>
  return <div className="qa">
    <div className="title-row">
      <div><h1>问保脉</h1><p>{profile.displayName} · {role} · {profile.team}</p></div>
      <button className="qa-primary" onClick={openForm} disabled={busy || failed}><Plus size={17}/>新对话</button>
    </div>
    {failed ? <section className="notice" role="alert"><h2>暂时无法读取会话范围</h2>
      <button className="reload" onClick={() => { select(undefined); refresh() }}>重新加载</button>
    </section> : <div className="qa-layout">
      <aside className="qa-rail">
        <section aria-label="知识库绑定">
          <h2><BookOpen/>知识库绑定</h2>
          {!scope ? <p>正在核对授权…</p> : !scope.libraries.length ? <p>暂无可绑定的知识库</p> :
            scope.libraries.map(base => <label key={base.id} className="qa-library">
              <input type="checkbox" disabled={!thread || busy} checked={thread?.baseIds.includes(base.id) ?? false}
                onChange={event => thread && write.mutate({ id: thread.id, key: crypto.randomUUID(),
                  input: { baseVersion: thread.version, baseIds: event.target.checked ? [base.id] : [] } })}/>
              <span>{base.name}<small>部门文件 · 可见 {base.publishedCount} 份生效文档</small></span>
            </label>)}
          {scope && !!scope.libraries.length && <p>{thread ? '勾选后自动保存到当前对话' : '新建对话后可勾选'}</p>}
        </section>
        <section aria-label="我的对话">
          <h2><History/>我的对话</h2>
          {!rows.length && <p>{history.isPending ? '正在读取…' : '还没有对话'}</p>}
          <div className="qa-history">{rows.map(row => <button key={row.id} disabled={busy}
            aria-current={row.id === id} onClick={() => {
              write.reset()
              if (row.id === id) void detail.refetch()
              else select(row.id)
            }}>
            <MessageCircle size={16}/><span>{row.title}<small>{time.format(new Date(row.createdAt))}</small></span>
          </button>)}</div>
          {history.hasNextPage && <button className="reload" disabled={history.isFetching}
            onClick={() => history.fetchNextPage()}>更早的对话</button>}
        </section>
      </aside>
      <section className="qa-dialogue" aria-label="当前对话">
        <div className="qa-top"><h2>{thread?.title ?? '对话空间'}</h2>
          <button className="reload" aria-label="刷新范围" disabled={busy || detail.isFetching} onClick={refresh}>
            <RefreshCw size={16}/></button>
        </div>
        {scope && <div className="qa-scope"><span><ShieldCheck size={15}/>{scopeName}</span>
          <span>已绑定 {count} 个知识库</span></div>}
        {thread?.scopeChanged && <p className="qa-warning" role="status">范围已更新，部分来源不可用。请核对当前绑定。</p>}
        {!creating && error}
        <div className="qa-intro">
          <img src="/pulse.svg" alt="" width="54" height="54"/>
          <h2>{!scope ? '正在核对范围…' : !thread ? '开始一段私人对话' :
            count ? '已保存本次对话的范围' : '尚未绑定知识库'}</h2>
          <p>{!scope ? '' : !thread ? '为对话取个标题，方便下次继续。' :
            count ? '仅使用所选知识库中你有权查看的内容。' : scope.libraries.length ?
              '选择一个已授权的知识库。未绑定时不会检索。' : '当前账户没有知识库授权，无法检索。'}</p>
          {!thread && scope && <button className="qa-start" onClick={openForm} disabled={busy}>创建对话</button>}
        </div>
        <div className="qa-foot"><LockKeyhole size={15}/>仅本人可见 · 暂未开放问题发送
          {scope && <time>核验于 {time.format(new Date(scope.checkedAt))}</time>}</div>
      </section>
      <aside className="qa-evidence" aria-label="证据面板">
        <h2><FileSearch/>证据来源</h2>
        <p>暂无引用</p><p>回答引用的部门文件和跟进记录会显示在这里。</p>
      </aside>
    </div>}
    {creating && <dialog aria-label="新对话" ref={node => { if (node && !node.open) node.showModal() }}
      onCancel={event => { if (busy) event.preventDefault() }} onClose={() => showForm(false)}>
      <form onSubmit={event => {
        event.preventDefault()
        if (!title.trim() || busy) return
        const retry = write.variables && !('id' in write.variables) && write.variables.input.title === title.trim()
        write.mutate(retry && write.variables ? write.variables : { key: crypto.randomUUID(), input: { title: title.trim() } })
      }}>
        <div className="qa-top"><h2>新对话</h2><button type="button" aria-label="关闭" disabled={busy}
          onClick={() => showForm(false)}><X size={18}/></button></div>
        <label>对话标题<input autoFocus required maxLength={80} placeholder="例如，续保条款核对"
          disabled={busy} value={title} onChange={e => { write.reset(); setTitle(e.target.value) }}/></label>
        <p>沿用上次保存且仍获授权的知识库绑定。</p>
        {error}
        <button className="qa-primary" disabled={busy || !title.trim()}>创建</button>
      </form>
    </dialog>}
  </div>
}
