# W5 独立问答

承接 [W4 Day 5](https://github.com/SUPERB1538/SalesPulse/commit/a437b71d3020010d27dbff8ccc1cbedebad30b44)。按含 Redis 的 14 周时间表 W5 目标和产品设计 V2.0 第 7 章拆分。周末验收目标为 A0/A1 同题按各自权限取证，有依据时附引用，无依据或越权时明确拒答。

| 进度 | 交付内容 | 验收重点 |
| --- | --- | --- |
| Day 1 已完成 | 独立入口、私人会话、绑定与范围快照 | 账号隔离、撤权、空绑定、幂等与并发 |
| Day 2 已完成 | Java 为问答提供内部作用域、最新记录和证据读取接口 | 身份与会话绑定，按当前版本及权限取数 |
| Day 3 已完成 | FastAPI、LangGraph 路由与混合取证 | Milvus、OpenSearch、RRF 融合，回查 PostgreSQL |
| Day 4 已完成 | OpenAI 兼容模型、SSE、Redis 限流和连接管理 | 引用白名单、拒答、超时与断线处理 |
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

在仓库根目录用 PowerShell 7 执行。浏览器验收需要本机 Chrome 和 Keycloak 演示账号。测试浏览器将已注册的回调地址映射到随机本地端口。[qa-e2e](../../Frontend/insurepulse-web/scripts/qa-smoke.mjs) 复用 W4 的临时数据库和随机 Spring 端口，退出时清理临时库，不往演示库写入对话。W4 回归另需已准备的本机向量环境，见 [W4 验收](week-04.md#隔离验收)。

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

## Day 3 混合检索与证据复核

承接 [Day 2 提交](https://github.com/SUPERB1538/SalesPulse/commit/98665b21584df62a863c521f37e8a37947ce54b8)。[FastAPI 和 LangGraph](../../Backend/Python/insurepulse-ai/src/insurepulse_ai/qa.py) 根据问题选择来源，返回已核对权限及版本的证据候选。此阶段不调用生成模型，页面尚不能发送问题。

### 本机启动

先按 [Python 环境](environment.md#python-ai-与-worker) 准备检索服务和 CA 证书，按 Day 2 准备 `QA_TOOL_PASSWORD`。AI 和 Worker 共享 [BGE-M3 权重与校验逻辑](../../Backend/Python/insurepulse-search/src/insurepulse_search/embedding.py)，沿用 `BGE_M3_DIR`。两者有独立的虚拟环境，各自加载模型，同时运行时需要为两个实例预留内存或显存。

```powershell
./Backend/Python/dev.ps1 model
uv --directory Backend/Python/insurepulse-worker sync --locked --extra vector --inexact
uv --directory Backend/Python/insurepulse-ai sync --locked --extra vector --inexact
# 手动联调时，在不同终端分别启动 Java 和带检索依赖的 FastAPI
./Backend/Java/insurepulse-api/dev.ps1 run
./Backend/Python/dev.ps1 qa
```

`qa` 和 `ai` 共用一个服务端口，启动其中一个即可。`ai` 默认安装的依赖可用于健康检查和反馈建议。完整问答检索使用 `qa`。就绪检查只探测索引服务，首次向量查询才加载模型。

### 内部调用与结果

受信调用方使用 Day 2 签发的短时授权，向 Python 发送 `POST /internal/v1/qa/threads/{thread}/versions/{version}/retrieve`。必须带 `X-QA-Key` 和 `X-QA-Grant`，禁止携带用户 Authorization。请求体只接受问题，如 `{"question":"对照条款和客户反馈，住院医疗保险免赔额是多少？"}`。长度为 1 至 500 字符。连续长数字、邮箱等命中脱敏规则时返回 422。该检查不能识别全部个人信息。接口不进入公开 OpenAPI。图执行时关闭追踪，不持久化问题、凭据和证据。

| 路由 | 处理方式 |
| --- | --- |
| `latest` | “我的最新跟进”等通用列表直接从 Java 读取最多 10 条当前反馈，保留记录和确认时间。带具体主题的反馈问题走索引。 |
| `documents` / `feedback` | 条款、合同等查文档，客户反馈、异议等查已确认反馈。 |
| `mixed` | 同时涉及两类来源或规则无法明确区分时，按授权查两类。 |
| `unsupported` | 命中统计、导出、跨部门等规则时只核验范围，返回空证据。 |

1. [Java 工具客户端](../../Backend/Python/insurepulse-ai/src/insurepulse_ai/qa_tools.py) 独立翻页获取两类允许访问的 ID 和版本。每类每页最多 50 条，最多 10 页。任何一类为空时跳过该类索引。权限、库或租户发生变化时中止。
2. [检索与排序](../../Backend/Python/insurepulse-ai/src/insurepulse_ai/qa_search.py) 按租户、授权 ID 和对应版本预过滤，文档另限定知识库。Milvus 向量检索与 OpenSearch BM25 并行。每类来源的每条检索路径取前 10 个去重候选，以 RRF 累加各路的 `1 / (60 + 名次)`，同分按最佳名次、主键依次排序。
3. 最多回查前 10 个候选，通过 Java 再次校验当前权限和版本，只采用 PostgreSQL 返回的内容。单条证据 404 时跳过，最多返回 5 条。认证失败、授权失效或版本冲突时中止。分页超限、检索失败或响应契约异常返回 503，不使用部分结果。
4. 响应含 `intent`、`status`、`asOf` 和 `evidence`。每条证据有 `kind`、`source`、`ranks`、`rrf`。最新记录没有索引名次或融合分。状态 `verified` 表示来源已通过访问权限和版本复核，仍需判断证据与问题的相关性及充分性。`no_evidence` 和 `unsupported` 均返回空列表。

### Day 3 验收

准备好两个向量环境后运行上方验证命令。两项独立验收自行启动临时服务，使用临时库和随机回调端口。检索验收以离线模式加载已安装的向量依赖。

- Java 84 项、Python 118 项、前端 13 项通过。另通过 Ruff、OpenAPI 对照、TypeScript、生产构建和检索连接检查。[Python 测试](../../Backend/Python/insurepulse-ai/tests/test_qa.py) 涵盖路由、分页、跨页排序、RRF 去重、空授权、撤权、错误定位及上游故障。
- `qa-e2e` 验证四账号访问隔离、绑定与刷新、并发和 8 档屏宽。`feedback-e2e` 使用真实 Keycloak 登录、本机 BGE-M3、Milvus、OpenSearch 和 [FastAPI 应用内请求](../../Backend/Python/insurepulse-ai/tests/qa_acceptance.py)。同题下销售 A 无法得到同事的记录，主管 C 的两路检索都将目标记录排在第一。更正后只返回新修订。
- 测试文档从合成的已解析条款开始，不覆盖原件上传与扫描。Worker 实际分块和写入双索引，经两个账号提交、审批及发布后，同一问题取回条款正文和销售反馈。退出时清理合成索引记录与临时数据库。该样例用于核对流程与权限，未评估大规模召回率或答案质量。

## Day 4 带引用的回答与 SSE

承接 [Day 3 提交](https://github.com/SUPERB1538/SalesPulse/commit/f76070c6e1b0459b434d6ad8242ecb0ad62e3629)。[Java 网关](../../Backend/Java/insurepulse-api/src/main/java/com/insurepulse/qa/QaStreamController.java) 提供受 Keycloak 保护的问答事件流。[Python 编排](../../Backend/Python/insurepulse-ai/src/insurepulse_ai/qa_answer.py) 使用 Day 3 检索结果，按当前问题生成带编号的摘录。Day 5 再接入聊天页面、消息与证据面板。

### 模型配置与数据范围

沿用 Day 3 的 Java 和 `./Backend/Python/dev.ps1 qa` 启动方式。Python 首次使用时读取仓库根目录的模型设置，修改后重启该进程。QA 与反馈建议分别开关，已配置反馈模型的环境也默认只展示检索资料。

| 配置 | 行为 |
| --- | --- |
| `QA_PROVIDER=sources` 或未设置 | 不调用生成模型。最新记录直接展示 SQL 摘要，其他命中按资料模式返回。 |
| `QA_PROVIDER=model` | 仅在允许传输问题和已授权摘录时启用。使用 `LLM_BASE_URL`、`LLM_MODEL`、`LLM_API_KEY`，向兼容 OpenAI 的 `/chat/completions` 请求结构化 JSON。非回环地址仅允许 HTTPS 且要求密钥。 |

1. Java 接收 `POST /api/v1/qa/threads/{id}/messages`，使用 Bearer JWT，正文为 `{"version":2,"question":"住院医疗保险免赔额的条款是什么？"}`。版本取本次打开的会话绑定版本。问题为 1 至 500 字符。不要把令牌拼到 URL 中。浏览器可使用 `fetch` 发 POST 并按 SSE 空行拆分事件。
2. Java 只向本机 Python 的 `POST /internal/v1/qa/threads/{thread}/versions/{version}/answer` 转发问题、服务凭据和本次临时授权。问题中含明显敏感字段时拒答。模型输入只含问题及至多 5 条资料的临时编号、类型和文本。来源和问题中的明显注入指令、长数字和邮箱等按规则拦截。该检测无法保证识别全部敏感信息，外部服务只应用于获准发送的内容。
3. 要求主题检索的候选与问题至少有一组连续两个字符相同，筛选前去掉常见提问词，避免向量近邻单独触发回答。此规则可能漏掉同义表达，也不能证明语义相关。只接受本次白名单中的编号和对应完整原句，最多 3 条。禁止模型生成持久化 ID、链接、权限或各类操作。任一编号、原句或结构校验失败时整份拒答。最新跟进展示最多 3 条获准摘要，独立于生成模型和索引。
4. Java 收到结果后，重新检查短时授权，在一个新的数据库快照内复核会话、版本、ACL 和全部引用原句，再按来源逐条推送。以纯文本显示引用，不将来源文本当成 HTML。文件引用不授予原件下载权限。这里采用核验完成后分段发送，模型的原始 token 不对浏览器开放。

### 流式接口

响应为 `text/event-stream`，每个事件有本次连接 UUID、递增序号和单行 JSON 数据。事件含义如下。

| 事件 | 消费方式 |
| --- | --- |
| `qa.scope` | 确认绑定版本、知识库 ID 和反馈范围。仅表示已经开始处理。 |
| `qa.citation` | 引用号、来源类型、ID、版本、摘录及定位。文档带文件名、段落、页码与有效期，反馈带确认时间。 |
| `qa.delta` | 拼接已复核的文本，按 `citation` 对应引用号。另含数据时点 `asOf` 和路由 `intent`。区分部门文件与跟进观察。 |
| `qa.refusal` | `insufficient` 表示缺少可用依据，`unsupported` 表示问题超出当前能力，`redaction_required` 提醒脱敏，`invalid_citation` 表示未能核实引用。 |
| `qa.scope_changed` | 清空本次草稿并刷新会话。生成期间换绑、撤权或引用版本已变化时停止交付。 |
| `system.degraded` | `model_unavailable` 时仅展示资料。检索失败或网关等待超时不展示正文。 |
| `qa.done` | 一次请求结束。状态为 `answered`、`sources`、`refused`、`scope_changed` 或 `failed`。断线未收到结束事件时丢弃未完成结果，重新提问重新鉴权。当前不持久化、不跨连接重放。 |

- 开流前参数错误返回 400，认证或授权失败返回 401/403，他人会话返回 404，未绑定或绑定已改变返回 409，超限返回 429，依赖不可用返回 503。
- [Redis 限流](../../Backend/Java/insurepulse-api/src/main/java/com/insurepulse/qa/QaConnections.java) 按租户与账户原子检查最近 60 秒最多 10 次、同时最多 2 条连接。开发默认单实例最多 16 条。Redis 只记录短期授权、随机连接号及时间，不保存问题或回复。
- 模型最多等待 12 秒，Java 等待 Python 上限 20 秒，等待期间每 2 秒发送 SSE 注释心跳。连接超时 25 秒。完成或断线后释放连接、取消未完成调用并撤销本次授权，异常中断时连接租约 30 秒过期。

### Day 4 验收

沿用本页验证命令，`feedback-e2e` 增加了 [SSE 验收](../../Frontend/insurepulse-web/scripts/qa-stream-smoke.mjs)。它在本机随机端口启动 Uvicorn 和模拟的 OpenAI 兼容服务，使用真实的 Spring、Redis、Keycloak、PostgreSQL、BGE-M3、Milvus 和 OpenSearch。测试模型在本地运行，便于稳定复现错误引用、故障、超时及权限变化。例行验收不向外部模型发送数据。

- Java 89 项、Python 130 项、前端 13 项通过。另通过 Ruff、OpenAPI 与 Java 对照、TypeScript、生产构建及两项独立验收。
- 四账号页面验收覆盖 8 档屏宽。SSE 验收覆盖同题 A0 拒答和 A1 引用、文档与反馈混合引用、SQL 最新版本、无效引用整体拒答、服务不可用及 12 秒超时降级。
- 两条连接在等待模型时，第三条返回 429。中断其中一条后可再次提问。另一条在生成期间解除绑定后仅收到范围变化和结束事件，未交付引用和回答。隔离 Redis 测试另验证 60 秒滑动窗口、连接租约、重复释放和不同账户独立计数。
- 另用 `deepseek-flash` 单独验证一条合成免赔额问题，返回一条与演示条款逐字匹配的有效引用。该调用只验证真实模型接口与回答校验，未测量大规模回答质量或并发延迟。
