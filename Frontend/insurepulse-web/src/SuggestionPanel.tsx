import { useEffect, useRef, useState } from 'react'
import { ListChecks, RefreshCw } from 'lucide-react'
import { api, ApiError } from './session'
import type { components } from './api'

type Suggestion = components['schemas']['FeedbackSuggestion']
type Field = Suggestion['uncertainFields'][number]

const stages: Record<NonNullable<Suggestion['customerStage']>, string> = {
  LEAD: '初次接触', NEEDS_CONFIRMED: '需求已确认', SOLUTION: '方案沟通', PROPOSAL: '建议书',
  APPLICATION: '投保申请', WON: '已成交', LOST: '已失单', ON_HOLD: '暂缓跟进',
}
const intent: Record<NonNullable<Suggestion['intentLevel']>, string> = {
  A: 'A · 高', B: 'B · 中', C: 'C · 低 / 培育', D: 'D · 待判断',
}
const objections: Record<NonNullable<Suggestion['objectionCode']>, string> = {
  PRICE: '价格', COVERAGE: '保障范围', EXCLUSION: '免责条款', TRUST: '信任',
  UNDERWRITING: '核保', SERVICE: '服务', COMPETITOR: '竞品', OTHER: '其他',
}
const dateTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', dateStyle: 'medium', timeStyle: 'short', hour12: false,
})

function Preview({ data }: { data: Suggestion }) {
  const due = data.nextActionDueAt ? dateTime.format(new Date(data.nextActionDueAt)) + '（上海时间）' : data.dueText
  const rows: [Field, string, string | undefined][] = [
    ['summary', '摘要', data.summary],
    ['customerStage', '客户阶段', data.customerStage && stages[data.customerStage]],
    ['intentLevel', '意向等级', data.intentLevel && intent[data.intentLevel]],
    ['objectionCode', '主要异议', data.objectionCode && objections[data.objectionCode]],
    ['suggestedNextAction', '下一步', data.suggestedNextAction],
    ['nextActionDueAt', '到期时间', due],
  ]
  return <>
    <p className="suggestion-source">{data.provider === 'model' ? 'AI 建议 · ' + data.modelVersion : '本地规则提取'}
      {' · '}仅供核对，未写入草稿或发布。</p>
    <dl>{rows.map(([field, name, value]) => <div key={field}>
      <dt>{name}</dt><dd>{value || '未提及'}
        {(!value || data.uncertainFields.includes(field)) && <small>待确认</small>}
      </dd>
    </div>)}</dl>
  </>
}

type Props = { id: string, version: number, onDenied: (error: unknown) => void }

export function SuggestionPanel({ id, version, onDenied }: Props) {
  const [data, setData] = useState<Suggestion>()
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState('')
  const active = useRef<AbortController | null>(null)
  useEffect(() => () => active.current?.abort(), [])

  async function generate() {
    if (loading) return
    const controller = new AbortController()
    active.current = controller
    setLoading(true)
    setError('')
    setData(undefined)
    try {
      const response = await api('/api/v1/feedback/drafts/' + encodeURIComponent(id) +
        '/versions/' + version + '/suggestions', { method: 'POST', signal: controller.signal })
      const result: Suggestion = await response.json()
      if (!controller.signal.aborted) setData(result)
    } catch (reason) {
      if (controller.signal.aborted) return
      const status = reason instanceof ApiError ? reason.status : 0
      if (status === 401 || status === 403) return onDenied(reason)
      setError(status === 422 ? '发现疑似敏感信息，请脱敏并重新保存草稿。' :
        status === 409 || status === 404 ? '当前版本已不可用，请刷新后重新打开草稿。' :
        '建议服务暂不可用，已保存的草稿不受影响。')
    } finally {
      if (!controller.signal.aborted) setLoading(false)
    }
  }

  return <section className="suggestions" aria-label="跟进建议">
    <div className="draft-heading"><h2><ListChecks/>跟进建议</h2>
      <button className="reload" type="button" onClick={generate} disabled={loading}>
        {loading && <RefreshCw className="spin" size={15}/>}
        {loading ? '正在提取…' : data ? '重新生成' : '生成建议'}
      </button>
    </div>
    {error && <p role="alert">{error}</p>}
    <div aria-live="polite">{data && <Preview data={data}/>}</div>
  </section>
}
