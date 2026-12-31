import { useEffect, useRef, useState, type FormEvent } from 'react'
import { createPortal } from 'react-dom'
import { useQuery } from '@tanstack/react-query'
import { CheckCircle2, ChevronDown, Clock3, History, RefreshCw, TriangleAlert, X } from 'lucide-react'
import type { components } from './api'
import { api, ApiError, read } from './session'
import { products, type DraftInput } from './feedback'
import { stages, intent, objections, dateTime } from './feedbackLabels'
import './publication.css'

type Schema = components['schemas']
type Suggestion = Schema['FeedbackSuggestion']
type Confirmation = Schema['Confirmation']
export type Published = Schema['PublishedFeedback']
const endpoint = '/api/v1/feedback'

function shanghai(value?: string) {
  if (!value) return ''
  return new Date(Date.parse(value) + 8 * 3600000).toISOString().slice(0, 16)
}

type ReviewProps = {
  source: DraftInput | Published
  suggestion?: Suggestion
  close: () => void
  saved: (item: Published) => void
  onDenied: (error: unknown) => void
}

export function Review({ source, suggestion, close, saved, onDenied }: ReviewProps) {
  const dialog = useRef<HTMLDialogElement>(null)
  const request = useRef<{ body: string, key: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [confirmed, setConfirmed] = useState(false)
  const existing = 'revision' in source
  const initial = existing ? source : suggestion
  const action = existing ? source.suggestedNextAction : source.nextAction || suggestion?.suggestedNextAction
  const summary = initial?.summary ?? source.rawMessage.slice(0, 2000)
  useEffect(() => { dialog.current?.showModal() }, [])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    event.stopPropagation()
    if (busy || !confirmed) return
    const form = new FormData(event.currentTarget)
    const field = (name: string) => String(form.get(name) || '').trim() || undefined
    const due = field('due')
    const next = field('next')
    if (!field('summary')) return setError('请填写摘要。')
    if (!next && due) return setError('请补充下一步，或清除到期时间。')
    const input: Confirmation = {
      confirmed, summary: field('summary')!,
      customerStage: field('stage') as Confirmation['customerStage'],
      intentLevel: field('intent') as Confirmation['intentLevel'],
      objectionCode: field('objection') as Confirmation['objectionCode'],
      suggestedNextAction: next,
      nextActionDueAt: due ? due + ':00+08:00' : undefined,
      suggestionId: suggestion?.suggestionId,
    }
    const path = existing ? '/' + source.id + '/revisions/' + source.revision + '/revise'
      : '/drafts/' + source.draftId + '/versions/' + source.baseVersion + '/publish'
    const body = JSON.stringify(input)
    if (request.current?.body !== body) request.current = { body, key: crypto.randomUUID() }
    setBusy(true)
    setError('')
    try {
      const response = await api(endpoint + path, {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'Idempotency-Key': request.current.key }, body,
      })
      saved(await response.json())
    } catch (reason) {
      const status = reason instanceof ApiError ? reason.status : 0
      if (status === 401 || status === 403) return onDenied(reason)
      setError(status === 409 || status === 404 ? '记录已变化或已发布，请关闭后刷新列表。' :
        status === 422 ? '发现疑似敏感信息，请检查原文、摘要和下一步。' :
        status === 400 ? '请检查字段内容和时间。' : '暂时无法确认结果，可直接重试。')
    } finally { setBusy(false) }
  }

  return createPortal(<dialog ref={dialog} className="feedback-review" aria-labelledby="review-title"
    onCancel={event => { event.preventDefault(); if (!busy) close() }}>
    <form onSubmit={submit} autoComplete="off">
      <div className="section-heading"><h2 id="review-title">{existing ? '更正反馈' : '核对销售反馈'}</h2>
        <button type="button" className="close" aria-label="关闭核对" disabled={busy} onClick={close}><X/></button>
      </div>
      <p className="review-caption">{source.customerRef || '未关联客户'} · {source.productCode ? products[source.productCode] : '未关联产品'}
        {' · '}{existing ? '第 ' + source.revision + ' 版' : '草稿第 ' + source.baseVersion + ' 版'}</p>
      <blockquote>{source.rawMessage}</blockquote>
      <fieldset disabled={busy} onChange={e => { if (e.target.name !== 'confirmed') setConfirmed(false) }}>
        <label>摘要<textarea name="summary" rows={3} defaultValue={summary} required maxLength={2000}/></label>
        <div className="review-codes">
          <label>客户阶段<select name="stage" defaultValue={initial?.customerStage ?? ''}>
            <option value="">未确定</option>{Object.entries(stages).map(([k,v]) => <option key={k} value={k}>{v}</option>)}
          </select></label>
          <label>意向等级<select name="intent" defaultValue={initial?.intentLevel ?? ''}>
            <option value="">未确定</option>{Object.entries(intent).map(([k,v]) => <option key={k} value={k}>{v}</option>)}
          </select></label>
          <label>主要异议<select name="objection" defaultValue={initial?.objectionCode ?? ''}>
            <option value="">未确定</option>{Object.entries(objections).map(([k,v]) => <option key={k} value={k}>{v}</option>)}
          </select></label>
        </div>
        <label>下一步<input name="next" defaultValue={action} maxLength={500}/></label>
        <label>到期时间（上海时间）<input name="due" type="datetime-local" defaultValue={shanghai(initial?.nextActionDueAt)}/></label>
        {suggestion?.dueText && <small>原时间表述为“{suggestion.dueText}”，请核对后填写。</small>}
        <label className="review-consent"><input type="checkbox" name="confirmed" checked={confirmed}
          onChange={e => setConfirmed(e.target.checked)}/>我已核对原文和以上信息，确认本人及直属主管可见。</label>
      </fieldset>
      {error && <p role="alert">{error}</p>}
      <button className="enter" disabled={busy || !confirmed}>{busy ? '提交中…' : existing ? '确认更正' : '确认并发布'}</button>
    </form>
  </dialog>, document.body)
}

const indexLabels: Record<Published['indexState'], string> = {
  PENDING: '等待索引', INDEXING: '索引中', RETRYING: '等待重试', READY: '可检索',
  FAILED: '暂不可检索', SUPERSEDED: '已被更正版替代',
}

function IndexProgress({ row }: { row: Published }) {
  const state = row.indexState
  const Icon = state === 'READY' ? CheckCircle2 : state === 'FAILED' ? TriangleAlert :
    state === 'SUPERSEDED' ? History : Clock3
  return <span className="index-progress" data-state={state} aria-live="polite"
    title={state === 'READY' && row.indexedAt ? '索引完成于 ' + dateTime.format(new Date(row.indexedAt)) : undefined}>
    <Icon size={14} aria-hidden="true"/>{indexLabels[state]}
  </span>
}

function Details({ row }: { row: Published }) {
  return <div className="feedback-details">
    <p>{row.summary}</p>
    <p>{[row.customerStage && stages[row.customerStage], row.intentLevel && intent[row.intentLevel],
      row.objectionCode && objections[row.objectionCode]].filter(Boolean).join(' · ')}</p>
    {row.suggestedNextAction && <p>下一步　{row.suggestedNextAction}</p>}
    {row.nextActionDueAt && <p>到期时间　{dateTime.format(new Date(row.nextActionDueAt))}（上海时间）</p>}
  </div>
}

function Revisions({ id, revision }: { id: string, revision: number }) {
  const history = useQuery({
    queryKey: ['feedback-history', id, revision], retry: false, gcTime: 0, refetchInterval: 30000,
    queryFn: ({ signal }) => read<Published[]>(endpoint + '/' + id + '/revisions', signal),
  })
  if (history.error) return <p role="alert">历史记录暂不可见。</p>
  return <div className="revision-list">{history.data?.map(item => <section key={item.revision}>
    <strong>第 {item.revision} 版 · {dateTime.format(new Date(item.confirmedAt))}</strong>
    {item.indexState === 'SUPERSEDED' && <IndexProgress row={item}/>}
    <Details row={item}/>
  </section>) ?? '正在读取…'}</div>
}

export function Publications({ account, notice }: { account: string, notice: string }) {
  const [expanded, expand] = useState<string>()
  const [editing, edit] = useState<Published>()
  const [message, setMessage] = useState(notice)
  const list = useQuery<Published[]>({
    queryKey: ['published-feedback', account], retry: false, gcTime: 0,
    refetchInterval: query => query.state.data?.some(row =>
      ['PENDING', 'INDEXING', 'RETRYING'].includes(row.indexState)) ? 3000 : 30000,
    queryFn: ({ signal }) => read<Published[]>(endpoint, signal),
  })

  if (list.error) return <div className="notice" role="alert">无法读取正式反馈，请检查权限后重试。
    <button className="enter" onClick={() => list.refetch()}>重新加载</button></div>
  return <section className="published-feed">
    <div className="section-heading"><h2>最近发布</h2>
      <button className="reload" onClick={() => list.refetch()} disabled={list.isFetching}><RefreshCw size={16}/>刷新反馈</button>
    </div>
    {message && <p role="status">{message}</p>}
    {!list.data ? <p>正在读取…</p> : !list.data.length ? <div className="notice">暂无可见的正式反馈</div> :
      list.data.map(row => <article key={row.id}>
        <div className="published-meta"><strong>{row.owner} · {row.customerRef || '未关联客户'}</strong>
          {row.productCode && <span>{products[row.productCode]}</span>}
          <IndexProgress row={row}/>
          <time>{dateTime.format(new Date(row.confirmedAt))} · 第 {row.revision} 版</time>
        </div>
        {row.indexState === 'FAILED' && <p className="index-warning">反馈已保存，索引未完成。请联系管理员排查，无需重复发布。</p>}
        <Details row={row}/>
        <details><summary><ChevronDown size={15}/>跟进原文</summary><blockquote>{row.rawMessage}</blockquote></details>
        <div className="published-controls">
          <button className="reload" aria-expanded={expanded === row.id}
            onClick={() => expand(expanded === row.id ? undefined : row.id)}><History size={15}/>修订历史</button>
          {row.canRevise && <button className="new-draft" onClick={() => edit(row)}>更正反馈</button>}
        </div>
        {expanded === row.id && <Revisions id={row.id} revision={row.revision}/>}
      </article>)}
    {editing && list.data?.some(item => item.id === editing.id && item.canRevise) &&
      <Review source={editing} close={() => edit(undefined)}
        onDenied={() => { edit(undefined); void list.refetch() }}
        saved={item => {
          edit(undefined)
          setMessage('已保存第 ' + item.revision + ' 版。')
          void list.refetch()
        }}/>}
  </section>
}
