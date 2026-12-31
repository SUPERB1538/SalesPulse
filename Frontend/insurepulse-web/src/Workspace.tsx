import { lazy, Suspense, useEffect, useState } from 'react'
import { Link, NavLink, useLocation } from 'react-router'
import { useQuery } from '@tanstack/react-query'
import { MessageCircle, NotebookPen, BookOpen, LayoutDashboard, Activity, ArrowRight, Building2, ChevronRight, CircleAlert, FileText, FolderLock,
  Layers3, LogOut, RefreshCw, ShieldCheck, UsersRound, X } from 'lucide-react'
import { ApiError, loadDetail, loadWorkspace, signIn, signOut } from './session'
import './workspace.css'
import { Knowledge } from './KnowledgePage'

const AskPage = lazy(() => import('./AskPage'))
const Feedback = lazy(() => import('./FeedbackPage'))

const roles: Record<string, string> = {
  sales: '销售顾问', team_lead: '团队主管', system_admin: '系统管理员',
}
const scopeNames: Record<string, string> = { A0: '本人', A1: '本人及直属团队' }

function Brand() {
  return <Link to="/" className="brand"><img src="/pulse.svg" width="36" height="36" alt=""/>保脉 <span>InsurePulse</span></Link>
}

function MonitorLink() {
  return <Link className="monitor-link" to="/monitor"><Activity size={17}/>服务监控</Link>
}

function Illustration() {
  return <svg viewBox="0 0 500 370" className="folio" aria-hidden="true">
    <defs>
      <linearGradient id="paper" x2="0.9" y2="1"><stop stopColor="white"/><stop offset="1" stopColor="#dedffe"/></linearGradient>
      <linearGradient id="shield" x1="0" y1="0" x2=".7" y2="1"><stop stopColor="#6be1d9"/><stop offset="1" stopColor="#1999ab"/></linearGradient>
      <pattern id="dots" width="18" height="18" patternUnits="userSpaceOnUse"><circle cx="1.5" cy="1.5" r="1.4" fill="white" opacity=".35"/></pattern>
    </defs>
    <rect width="500" height="370" fill="url(#dots)"/>
    <g fill="none" stroke="white" opacity=".25">
      {[124,159,192].map(r => <circle key={r} cx="250" cy="192" r={r}/>)}
    </g>
    <g transform="translate(156 55) rotate(10 100 125)">
      <rect width="196" height="248" rx="20" fill="#9e9afb" stroke="#dcdcff" strokeWidth="2"/>
    </g>
    <g transform="translate(133 58) rotate(-9 100 123)">
      <rect y="8" width="196" height="248" rx="19" fill="#312889" opacity=".2"/>
      <rect width="196" height="248" rx="19" fill="url(#paper)"/>
      <rect x="22" y="25" width="47" height="47" rx="13" fill="#6654df"/>
      <path d="M29 49h8l5-12 7 24 5-15 3 3h6" fill="none" stroke="white" strokeWidth="3" strokeLinejoin="round"/>
      <path d="M85 40h82" stroke="#8275eb" strokeWidth="10" strokeLinecap="round"/>
      <path d="M85 59h52 M28 103h136 M28 123h101 M28 143h123" stroke="#c3c4f1" strokeWidth="8" strokeLinecap="round"/>
      <path d="M27 202q20-38 24-11t19 0 22 8l23-6" fill="none" stroke="#887cf2" strokeWidth="4" strokeLinecap="round"/>
    </g>
    <g transform="translate(267 175) rotate(9 60 68)">
      <path d="M65 2Q96 23 129 24V76Q126 115 65 148Q4 115 1 76V24Q34 23 65 2" fill="url(#shield)" stroke="#bbf7f4" strokeWidth="5"/>
      <path d="M38 74l19 19 37-44" stroke="white" strokeWidth="11" strokeLinecap="round" strokeLinejoin="round" fill="none"/>
    </g>
    <path d="M82 85v30m-15-15h30m302 12v22m-11-11h22M98 267v18m-9-9h18" stroke="white" strokeWidth="4" strokeLinecap="round"/>
  </svg>
}

export function Login({ failed = false }: { failed?: boolean }) {
  const [busy, setBusy] = useState(false)
  function login() {
    setBusy(true)
    signIn().catch(() => location.replace('/'))
  }
  return <div className="entry">
    <div className="shell entry-bar"><Brand/><MonitorLink/></div>
    <main className="welcome">
      <div className="welcome-art"><Illustration/></div>
      <div className="welcome-copy">
        <span className="eyebrow"><ShieldCheck size={17}/>企业统一认证</span>
        <h1>{failed ? '登录未完成' : '登录保脉工作台'}</h1>
        <p>{failed ? '请检查网络和登录服务，然后重新尝试。' : '使用企业账号登录，查看你的团队归属、数据范围与跟进记录。'}</p>
        <button className="enter" disabled={busy} onClick={failed ? () => location.replace('/') : login}>
          {failed ? '返回登录页' : busy ? '正在跳转…' : '使用企业账号登录'}<ArrowRight size={19}/>
        </button>
      </div>
    </main>
  </div>
}

function Detail({ id, close }: { id: string, close: () => void }) {
  const result = useQuery({
    queryKey: ['record', id], queryFn: ({ signal }) => loadDetail(id, signal),
    gcTime: 0, retry: false, refetchInterval: 30000,
  })
  return <dialog ref={node => { if (node && !node.open) node.showModal() }} onClose={close}
    onClick={e => { if (e.target === e.currentTarget) close() }} aria-label="跟进详情">
    <article>
      <div className="section-heading"><h2>跟进详情</h2>
        <button className="close" aria-label="关闭" onClick={close}><X size={20}/></button>
      </div>
      {result.isError ? <p role="alert">记录已不可用，请刷新工作台。</p> : result.data ?
        <><span className="example">模拟记录</span><h3>{result.data.title}</h3>
          <p>{result.data.detail}</p><p className="tip">负责人　{result.data.owner}</p></> : <p>正在读取…</p>}
    </article>
  </dialog>
}

export function Workspace() {
  const { pathname } = useLocation()
  const [leaving, setLeaving] = useState(false)
  const [selected, select] = useState<string>()
  const { data, error, isFetching, refetch } = useQuery({
    queryKey: ['workspace', pathname === '/workspace'],
    queryFn: ({ signal }) => loadWorkspace(signal, pathname === '/workspace'), retry: false, gcTime: 0, refetchInterval: 30000,
  })
  const current = !error && !leaving ? data : undefined
  const profile = current?.account
  const scope = profile?.scopeCode
  const status = error instanceof ApiError ? error.status : 0
  useEffect(() => {
    if (!current?.records.some(row => row.id === selected)) select(undefined)
  }, [current, selected])
  function logout() {
    setLeaving(true)
    signOut().catch(() => location.replace('/'))
  }
  return <>
    <header><div className="shell workspace-nav">
      <Brand/>
      <nav aria-label="工作区">
        <NavLink to="/ask"><MessageCircle/>问保脉</NavLink>
        <NavLink to="/workspace"><LayoutDashboard/>工作台</NavLink>
        <NavLink to="/feedback"><NotebookPen/>销售反馈</NavLink>
        <NavLink to="/knowledge"><BookOpen/>部门知识库</NavLink>
      </nav>
      <MonitorLink/>
      <button className="leave" onClick={logout} disabled={leaving}><LogOut size={16}/>退出登录</button>
    </div></header>
    <main className="shell workspace">
      {leaving ? <p>正在退出…</p> : error ?
        <section className="notice" role="alert"><CircleAlert/>
          <h2>{status === 403 ? '账户暂不可用' : status === 401 ? '登录已过期' : '暂时无法读取工作台'}</h2>
          <p>{status === 403 ? '请联系管理员确认账户状态和团队归属。' :
            status === 401 ? '请重新登录后继续。' : '请检查网络连接，稍后重试。'}</p>
          <button className="enter" onClick={status === 401 ? () => signIn() : () => refetch()}>
            {status === 401 ? '重新登录' : '重新加载'}</button>
        </section> : !profile || !current ? <p role="status">正在读取账户…</p> :
        pathname === '/ask' ? <Suspense fallback={<p>正在加载问保脉…</p>}>
          <AskPage key={profile.accountId} profile={profile} role={profile.roles.map(r => roles[r] || r).join(' · ') || '未分配角色'}/>
        </Suspense> :
        pathname === '/feedback' ? <Suspense fallback={<p>正在加载反馈页面…</p>}>
          <Feedback key={profile.accountId} account={profile.accountId}/>
        </Suspense> :
        pathname === '/knowledge' ? <Knowledge key={profile.accountId}/> : <>
          <div className="title-row"><h1>我的工作台</h1>
            <button className="reload" disabled={isFetching} onClick={() => refetch()}>
              <RefreshCw size={15} className={isFetching ? 'spin' : ''}/>刷新</button>
          </div>
          <section className="account-panel" aria-label="当前账户">
            <div className="profile">
              <span className="avatar">{profile.displayName.trim().slice(-1)}</span>
              <div><h2>{profile.displayName}</h2>
                <p>{profile.roles.map(role => roles[role] || role).join(' · ') || '未分配角色'}</p>
              </div>
            </div>
            <div className="affiliation">
              <span><Building2/>{profile.organization}</span>
              <span><UsersRound/>{profile.department}　/　{profile.team}</span>
            </div>
            <div className="scope-box"><span><ShieldCheck/>当前数据范围</span>
              <strong>{scope && <b>{scope}</b>}{scope ? scopeNames[scope] || '未识别范围' : '无客户明细权限'}</strong>
            </div>
          </section>
          <section aria-label="可见跟进记录">
            <div className="section-heading">
              <h2>可见跟进记录 <span className="count">{current.records.length}</span></h2>
              <span className="example"><Layers3 size={14}/>模拟数据</span>
            </div>
            <div className="visible-list">
              {current.records.length === 0 ?
                <div className="empty"><FolderLock size={36}/><h3>暂无可见记录</h3>
                  <p>{scope ? '当前范围内还没有跟进记录。' : '当前账户未获客户明细授权。'}</p></div> :
                current.records.map(record =>
                  <button className="record-row" key={record.id} onClick={() => select(record.id)}>
                    <span className="icon"><FileText size={21}/></span>
                    <strong>{record.title}</strong><span>负责人　{record.owner}</span><ChevronRight size={18}/>
                  </button>)}
            </div>
          </section>
          {selected && current.records.some(row => row.id === selected) &&
            <Detail id={selected} close={() => select(undefined)}/>}
        </>}
    </main>
  </>
}
