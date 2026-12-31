import { useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { BrowserRouter, Navigate, NavLink, Link, useLocation } from 'react-router'
import Button from 'antd/es/button'
import ConfigProvider from 'antd/es/config-provider'
import Switch from 'antd/es/switch'
import {
  Activity, ArrowUpRight, BookOpen, ChevronRight, CircleAlert, CircleCheck,
  Cpu, Database, History, Laptop, Monitor, RefreshCw, Server, X,
} from 'lucide-react'
import {
  appendSnapshot, checkServices, endpoint, healthyCount, services, statusLabel,
  type Probe, type Service, type Snapshot,
} from './health'
import './style.css'
import { initialize } from './session'
import { Login, Workspace } from './Workspace'

const catalog = {
  web: { title: '前端应用', stack: 'React · Vite', icon: Monitor, path: '/health.json',
    detail: '从浏览器请求页面所在站点的健康文件，检查静态资源是否可访问。' },
  api: { title: '业务接口', stack: 'Java · Spring Boot', icon: Server, path: endpoint,
    detail: 'Java API 通过 Actuator 检查应用、PostgreSQL 与 Redis 的就绪状态。' },
  ai: { title: 'AI 服务', stack: 'Python · FastAPI', icon: Cpu, path: '/health/readiness',
    detail: '由 Java API 访问内部 AI 服务，检查 Milvus 和 OpenSearch 连接及中文分词。' },
}
const apiDocs = import.meta.env.VITE_API_BASE_URL + '/swagger-ui/index.html'
const time = (ms: number) => new Date(ms).toLocaleTimeString('zh-CN', { hour12: false })
const latency = (p?: Probe) => p?.latencyMs == null ? '—' : p.latencyMs

function PulseArt() {
  return <svg aria-hidden="true" className="pulse-art" viewBox="0 0 680 180" preserveAspectRatio="none">
    <defs>
      <pattern id="grid" width="16" height="16" patternUnits="userSpaceOnUse">
        <circle cx="1" cy="1" r="1" fill="#fff" opacity=".21" />
      </pattern>
      <linearGradient id="beam">
        <stop stopColor="#fff" stopOpacity="0"/><stop offset=".55" stopColor="#fff"/>
        <stop offset=".82" stopColor="#cdfafa"/><stop offset="1" stopColor="#fff" stopOpacity=".2"/>
      </linearGradient>
    </defs>
    <rect width="680" height="180" fill="url(#grid)" />
    {Array.from({length: 28}, (_, i) =>
      <path key={i} fill="none" stroke="white" strokeOpacity=".15" strokeWidth=".9"
        d={`M0 ${100+i*5} C180 ${220-i*4} 230 ${8+i*7} 390 ${106+i*2} S590 ${60-i*4} 720 ${10+i*5}`}/>)}
    <path className="signal" d="M0 102 H198 L216 102 L229 90 L241 102 H285 L299 69 L316 129 L345 32 L368 146 L388 84 L401 102 H447 L459 92 L473 102 H682" fill="none" stroke="url(#beam)" strokeWidth="3" strokeLinejoin="round"/>
    {[ [216,102], [345,32], [473,102], [563,102] ].map(([x,y]) =>
      <g key={x}><circle cx={x} cy={y} r="11" fill="#fff" opacity=".18"/><circle cx={x} cy={y} r="4" fill="#fff"/></g>)}
  </svg>
}

function Badge({ probe }: { probe?: Probe }) {
  return <span className={'badge ' + (probe?.status ?? '')}>
    <i />{probe ? statusLabel[probe.status] : '检查中'}
  </span>
}

function Records({ rows, full }: { rows: Snapshot[], full: boolean }) {
  return <section className="records">
    <div className="section-heading">
      <h2>{full ? '本次会话' : '最近检查'}</h2>
      {full ? <small>最近 {rows.length} 次 · 最多保留 60 次</small> :
        <Link to="/history">全部记录 <ChevronRight size={16}/></Link>}
    </div>
    <div className="table-wrap">
      <table>
        <thead><tr><th>检查时间</th>{services.map(id => <th key={id}>{catalog[id].title}</th>)}<th>检查结果</th></tr></thead>
        <tbody>
          {!rows.length && <tr><td colSpan={5}>正在检查服务…</td></tr>}
          {rows.map(row => <tr key={row.at}>
            <td>{time(row.at)}</td>
            {services.map(id => <td key={id}><span className={'cell ' + row[id].status}>
              <i/>{row[id].status === 'UP' ? latency(row[id]) + ' ms' : statusLabel[row[id].status]}
            </span></td>)}
            <td>{healthyCount(row) === 3 ? '全部正常' : healthyCount(row) + ' / 3 正常'}</td>
          </tr>)}
        </tbody>
      </table>
    </div>
  </section>
}

function Details({ service, probe, close }: { service: Service, probe?: Probe, close: () => void }) {
  const ref = useRef<HTMLDialogElement>(null)
  const item = catalog[service]
  useEffect(() => { ref.current?.showModal() }, [])
  return <dialog ref={ref} onClose={close} aria-labelledby="details-title"
    onClick={e => { if (e.target === ref.current) ref.current?.close() }}>
    <article>
      <div className="section-heading">
        <h2 id="details-title">{item.title}</h2>
        <button className="close" aria-label="关闭" onClick={() => ref.current?.close()}><X size={20}/></button>
      </div>
      <Badge probe={probe}/><p>{item.detail}</p>
      <code>GET {item.path}</code>
      <p className="tip">{probe?.status === 'UNKNOWN' ? '请先恢复 Java API 连接，再检查 AI 服务。' :
        probe && probe.status !== 'UP' ? '请检查对应进程与依赖服务，再重新检查。' :
        '检查耗时包含该服务的依赖检查时间。'}</p>
    </article>
  </dialog>
}

function Dashboard() {
  const full = useLocation().pathname === '/history'
  const [auto, setAuto] = useState(true)
  const [selected, select] = useState<Service>()
  const [history, setHistory] = useState<Snapshot[]>([])
  const { data, isFetching, refetch } = useQuery({
    queryKey: ['health'], queryFn: checkServices, retry: false, networkMode: 'always',
    refetchInterval: auto ? 30000 : false, refetchOnWindowFocus: false,
  })
  useEffect(() => {
    if (data) setHistory(rows => appendSnapshot(rows, data))
  }, [data])
  const count = data ? healthyCount(data) : 0
  const ok = count === services.length
  const Mark = !data ? Activity : ok ? CircleCheck : CircleAlert
  return <>
    <header><div className="shell bar">
      <Link className="brand" to="/"><img src="/pulse.svg" alt="" width="36" height="36"/>保脉 <span>InsurePulse</span></Link>
      <nav>
        <NavLink to="/monitor" end><Activity/>服务监控</NavLink>
        <NavLink to="/history"><History/>检查记录</NavLink>
      </nav>
      <div className="tools">
        <Link to="/workspace"><Laptop/>工作台</Link>
        <a href={apiDocs} target="_blank" rel="noreferrer"><BookOpen/>API 文档<ArrowUpRight size={14}/></a>
      </div>
    </div></header>
    <main className="shell">
      <div className="title-row">
        <div><h1>{full ? '检查记录' : '运行概览'}</h1>
          <p>{full ? '记录仅保留在当前页面，刷新后重新开始。' :
            data ? '最近检查于 ' + time(data.at) : '正在获取最新状态…'}</p>
        </div>
        <div className="controls">
          <label><Switch size="small" aria-label="自动刷新" checked={auto} onChange={setAuto}/>每 30 秒刷新</label>
          <Button type="primary" icon={<RefreshCw size={16} className={isFetching ? 'spin' : ''}/>}
            disabled={isFetching} onClick={() => refetch()}>{isFetching ? '检查中' : '立即检查'}</Button>
        </div>
      </div>
      {!full && <>
        <section className={'hero' + (data && !ok ? ' degraded' : '')} aria-live="polite">
          <PulseArt/>
          <div className="mark"><Mark size={39} strokeWidth={1.8}/></div>
          <div><h2>{!data ? '正在检查服务' : ok ? '所有服务运行正常' : '部分服务需要检查'}</h2>
            <p>{data ? <><strong>{count} / 3</strong> 个服务正常</> : '连接本地开发环境…'}</p>
          </div>
        </section>
        <div className="section-heading"><h2>服务详情</h2></div>
        <div className="cards">
          {services.map(id => {
            const item = catalog[id]
            const probe = data?.[id]
            return <button key={id} className={'card ' + id} onClick={() => select(id)} aria-label={item.title + '详情'}>
              <span className="card-top">
                <span className="icon"><item.icon size={23}/></span>
                <span className="service">{item.title}<small>{item.stack}</small></span>
                <Badge probe={probe}/>
              </span>
              <span className="metric">检查耗时 <b>{latency(probe)}{probe?.latencyMs != null && <small> ms</small>}</b>
                <ChevronRight size={17}/></span>
            </button>
          })}
        </div>
      </>}
      <Records full={full} rows={full ? history : history.slice(0, 4)}/>
      <footer><Database size={14}/>仅展示本次会话的实际检查结果</footer>
    </main>
    {selected && <Details service={selected} probe={data?.[selected]} close={() => select(undefined)}/>}
  </>
}

function App({ state }: { state: 'guest' | 'active' | 'error' }) {
  const { pathname } = useLocation()
  if (pathname === '/monitor' || pathname === '/history') return <Dashboard/>
  if (state === 'active' && pathname === '/') return <Navigate to="/ask" replace/>
  return state === 'active' ? <Workspace/> : <Login failed={state === 'error'}/>
}

const client = new QueryClient()
const state = await initialize().then(ok => ok ? 'active' as const : 'guest' as const, () => 'error' as const)
createRoot(document.getElementById('root')!).render(
  <ConfigProvider theme={{token: {colorPrimary: '#5c49de', borderRadius: 9, controlHeight: 39, fontFamily: 'inherit'}}}>
    <QueryClientProvider client={client}><BrowserRouter><App state={state}/></BrowserRouter></QueryClientProvider>
  </ConfigProvider>
)
