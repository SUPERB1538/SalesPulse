# W5 独立问答

承接 [W4 Day 5](https://github.com/SUPERB1538/SalesPulse/commit/a437b71d3020010d27dbff8ccc1cbedebad30b44)。按含 Redis 的 14 周时间表 W5 目标和产品设计 V2.0 第 7 章拆分。周末验收目标为 A0/A1 同题按各自权限取证，有依据时附引用，无依据或越权时明确拒答。

| 进度 | 交付内容 | 验收重点 |
| --- | --- | --- |
| Day 1 已完成 | 独立入口、私人会话、绑定与范围快照 | 账号隔离、撤权、空绑定、幂等与并发 |
| Day 2 已完成 | Java 为问答提供内部作用域、最新记录和证据读取接口 | 身份与会话绑定，按当前版本及权限取数 |
| Day 3 计划 | FastAPI、LangGraph 路由与混合取证 | Milvus、OpenSearch、RRF 融合，回查 PostgreSQL |
| Day 4 计划 | OpenAI 兼容模型、SSE、Redis 限流和连接管理 | 引用白名单、拒答、超时与断线处理 |
| Day 5 计划 | 对话消息、证据面板和端到端验收 | 同题异权、来源回溯、异常回退 |

## Day 1 使用方式

已有 W4 演示环境可直接分别运行 Java 与前端。首次配置账号时按 [W2](week-02.md) 准备 Keycloak，并使用 `dev.ps1 run -SeedAccounts`。保留本机七项 Compose 服务和原有授权。启动 Java 时自动应用 [V13](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V13__qa_threads.sql)。

```powershell
./Backend/Java/insurepulse-api/dev.ps1 run
# 另一终端
pnpm --dir Frontend/insurepulse-web dev
```

1. 从[首页](http://127.0.0.1:5173/)登录，默认进入[问保脉](http://127.0.0.1:5173/ask)。仍可直接打开[工作台](http://127.0.0.1:5173/workspace)、销售反馈和部门知识库。
2. 用销售 A 创建对话，填写标题。首次无绑定，勾选销售部知识库后自动保存。新建第二个对话，核对其继承了上次仍获授权的选择。取消勾选并切回第一个对话，各自的绑定应独立。刷新默认打开最新创建的会话。
3. 主管 C 有 A1 范围，仍看不到其他人的私人对话。全新演示库中，销售 B 有 A0，但没有知识库成员授权。管理员 D 无客户明细或知识库授权。具体可见范围以当前数据库为准。
4. 本阶段可管理会话与绑定、查看核验时间和可见生效文档数。证据面板为空，暂不发送问题、不执行检索、不调用模型，无需启动 Python 服务或配置密钥。

## Day 1 契约和权限

所有端点使用 Keycloak Bearer 令牌。应用从签发者和主体解析账户，在事务内绑定租户和账户。PostgreSQL 强制行级安全策略按当前有效团队成员关系隔离。成员关系失效、账户禁用或调岗后，原会话不可访问。

| API | 行为 |
| --- | --- |
| `GET /api/v1/me/scope` | 按实时读取权限返回 A0/A1（无授权时省略）、可绑定的知识库和可见生效文档数 |
| `GET /api/v1/qa/threads` | 按创建时间倒序，每页最多 20 条，下一页传 `?before=上页末项ID` |
| `POST /api/v1/qa/threads` | 传 `{"title":"续保条款核对"}`，标题最多 80 字。上次保存的绑定已失效时创建空绑定 |
| `GET /api/v1/qa/threads/{id}` | 重开时计算实际绑定及当前范围，授权缩减或 A 范围改变时返回 `scopeChanged=true` |
| `PUT /api/v1/qa/threads/{id}/bindings` | 传 `{"baseVersion":1,"baseIds":[]}` 清空，或在数组中传一个已获准的库 ID，成功后追加新版本 |

- W3 当前每部门只有一个库。有效集合取已绑定与当前获准的交集。空集合不检索。文档仍受发布状态、有效期和文档 ACL 限制。绑定不会扩大客户反馈范围，快照不能代替后续检索鉴权。
- 两个写接口均要求 UUID 格式的 `Idempotency-Key`。同一请求重放返回当前重新鉴权的会话。非法参数返回 400，越权绑定返回 403，他人或不存在的会话返回 404，版本或请求键冲突返回 409。只读历史与绑定快照不允许原地更新。
- 页面使用账户隔离的内存查询，切换时重新请求，定期刷新间隔为 30 秒。问答首页不请求工作台记录或销售反馈列表。Day 1 不缓存授权决定。

## 验证

在仓库根目录用 PowerShell 7 执行。浏览器验收需要本机 Chrome、Keycloak 演示账号和空闲的登录回调端口（默认 5173）。[qa-e2e](../../Frontend/insurepulse-web/scripts/qa-smoke.mjs) 复用 W4 的临时数据库和随机 Spring 端口，退出时清理临时库，不往演示库写入对话。W4 回归另需已准备的本机向量环境，见 [W4 验收](week-04.md#隔离验收)。

```powershell
./Backend/Java/insurepulse-api/dev.ps1 verify
pnpm --dir Frontend/insurepulse-web api:check --from-java
pnpm --dir Frontend/insurepulse-web verify
./Backend/Python/dev.ps1 verify
./Backend/Java/insurepulse-api/dev.ps1 qa-e2e
./Backend/Java/insurepulse-api/dev.ps1 feedback-e2e
```

本机通过 Java 78 项、Python 94 项、前端 13 项、两项独立浏览器验收，以及 Ruff、OpenAPI 对照、类型检查和生产构建。四账号浏览器验收检查首页独立加载、绑定和清空、刷新、跨账户读写拒绝、并发冲突和幂等重放，覆盖 320 至 1440 像素的 8 档屏宽。W4 回归另验证真实发布、更正、双索引及旧证据失效。

## Day 2 内部问答工具

承接 [Day 1 提交](https://github.com/SUPERB1538/SalesPulse/commit/3b758d6ad67ba3ecbd4dc1f6698278d7401c708d)。Java 提供可检索版本清单、最新跟进及两类证据的回读接口。沿用 V13 和现有 RLS 策略，无需新迁移。问答页面的发送、模型生成和流式回复尚未接入。

### 服务凭据与短时授权

`QA_TOOL_PASSWORD` 是单独的服务端凭据。新环境由 `Deploy/config/New-LocalEnv.ps1` 生成。已有环境在仓库根目录用 PowerShell 7 运行以下命令，仅补齐缺失项。重启 Java 后生效，缺失或长度不足 32 字节时拒绝访问。不要复用模型密钥、Worker 密码或建议服务凭据。

```powershell
if (-not (Select-String -Quiet -LiteralPath .env -Pattern '^QA_TOOL_PASSWORD=')) {
    $key = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
    [IO.File]::AppendAllText((Resolve-Path .env), "`nQA_TOOL_PASSWORD=$key`n")
}
```

[内部接口](../../Backend/Java/insurepulse-api/src/main/java/com/insurepulse/qa/QaToolController.java) 共用路径前缀 `/internal/v1/qa/threads/{thread}/versions/{version}`，其中版本是会话绑定版本。全部请求携带 `X-QA-Key`。Vite 不代理内部路径，公开 OpenAPI 不包含这些接口。

1. 受信网关以用户的 Keycloak Bearer JWT 和服务凭据调用 `POST /grant`，无请求体。Java 内部也可直接调用 `QaTools.issue`。所有者、成员关系与绑定通过验证后返回 `token` 和 `expiresAt`。最长 60 秒，且不晚于用户 JWT 到期时间。
2. 读取接口使用 `X-QA-Grant` 传短时令牌，禁止再附带用户的 Authorization。服务凭据、用户令牌和短时令牌均不得放进提示词、URL、浏览器存储或日志。
3. Redis 键以 `insurepulse:qa:grant:` 加令牌摘要构成。值仅记录租户、账户、成员关系、会话、绑定版本、知识库、A 范围和截止时间。每次读取都在独立的 PostgreSQL 可重复读事务内核对当前权限和来源。换绑后旧授权不可用。文档或反馈 ACL 撤销后，即使令牌未到期，也无法取回被撤销的内容。

### 读取契约

见 [合成 JSON 样例](../../Backend/contracts/qa-tools.json) 和 [Java 实现](../../Backend/Java/insurepulse-api/src/main/java/com/insurepulse/qa/QaTools.java)。样例的四个顶层字段分别对应以下四个响应体。

| 相对路径 | 用法 |
| --- | --- |
| `GET /scope` | 返回租户、有效库、反馈范围、数据时点和两组 ID 与版本。每组最多 50 项。分别以 `nextDocument`、`nextFeedback` 作为下一次请求的 `afterDocument`、`afterFeedback`，各组首次返回空游标后即完成，忽略该组之后的返回值。两组都完成时结束。 |
| `GET /latest?limit=10` | 读取 1 至 50 条当前确认的反馈，每个反馈只保留最新修订，按确认时间倒序、ID 升序。返回 `asOf`、原记录时间与确认时间。待索引或索引失败仍可查，草稿不可查。 |
| `GET /feedback/{id}/revisions/{revision}` | 检索命中后复核当前修订、双索引完成状态与反馈 ACL。只返回确认摘要和结构化跟进字段，不包含草稿、原文、客户编号或内部租约。 |
| `GET /documents/{id}/versions/{documentVersion}/chunks/{ordinal}` | 从已绑定库读取仍生效且获准的指定片段，返回文件名、版本、有效期、块 ID、页码、段落、偏移和正文。读取片段不授予原件下载权。 |

- 两个索引均须按租户及对应的 ID 与版本对过滤。文档还须限定知识库，反馈按生效绑定和当前 A0/A1 授权清单限定。空集合直接跳过对应检索。索引返回的文本不能作为最终证据，逐条回查后再使用。最新跟进走 SQL，不依赖检索命中。
- 401/403 表示认证或授权失败。404 隐藏他人会话、不可读来源和已失效版本。409 表示未绑定、会话版本或授权范围变化，应先刷新范围。无效数量返回 400。Redis 记录过期或丢失时拒绝原授权，服务故障返回 503，不回退到全库查询。

### Day 2 验收

沿用上方验证命令。Java 84 项、Python 94 项、前端 13 项通过，另通过 OpenAPI 对照、生产构建、TypeScript、Ruff 与检索连接检查。

- 数据库和 HTTP 集成测试覆盖空绑定、跨会话、当前版本、权限撤销、文档片段定位、ACL 拒绝和撤回。单元测试模拟 Redis 记录丢失、过期、损坏和服务不可用。
- `qa-e2e` 使用四个真实本机账号验证独立页面、绑定、并发与隔离。`feedback-e2e` 中的 Node 验收进程代行内部调用方，使用临时服务凭据，验证销售 A 只见自己的记录、主管 C 见两名直属销售的记录。随后按 Java 授权清单访问本地 BGE-M3、Milvus 与 OpenSearch，回查反馈证据，并验证更正前的修订失效。此处不调用外部模型。
