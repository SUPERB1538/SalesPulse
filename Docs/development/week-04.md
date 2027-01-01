# W4 销售反馈与消息双索引

承接 [W3 Day 5](week-03.md) 的 `101d433`。含 Redis 的单人 MVP 时间表第 2 页按周验收，以下是结合产品设计 V2.0 §4.2 和 §8.2 拆分的日程。

| 进度 | 工作 | 验收 |
| --- | --- | --- |
| Day 1 已完成 | 快速录入与私人草稿 | 保存、回读、编辑、并发重试和账户隔离 |
| Day 2 已完成 | Python 生成结构化建议，Java 复查权限和版本，React 展示预览 | 低确定度字段标为待确认，原文保持不变 |
| Day 3 已完成 | 本人确认发布 | Java 事务写入正式反馈、修订、ACL、审计和 Outbox，拒绝非法状态变更 |
| Day 4 已完成 | Worker 写入 Milvus 和 OpenSearch | 只索引已确认版本，能重试并排除过期版本 |
| Day 5 已完成 | 发布状态与端到端验收 | 两名销售互不可见，主管见直属下属已确认记录，验证双路召回及延迟 |

## Day 1 本机复现

沿用 [W2 测试身份](week-02.md) 和已有数据卷。启动七项 Compose 服务后，从仓库根目录执行。升级已有 W3 演示库时也使用一次 `-SeedAccounts`，给两个销售账号各补一条合成客户引用。日常启动可省略这个参数。

```powershell
./Backend/Java/insurepulse-api/dev.ps1 run -SeedAccounts
```

另开终端启动前端。

```powershell
pnpm --dir Frontend/insurepulse-web dev
```

1. 用 `sales-a` 登录[销售反馈](http://127.0.0.1:5173/feedback)。选择 `CUST-7F3A` 和重疾险，输入「客户希望了解保障范围」，在下一步填写「周五电话回访」。也可以只填进展。
2. 点击「保存草稿」，刷新后在「最近草稿」中打开，修改并保存，检查版本从 1 变为 2。列表显示最近 20 份草稿的最新版本，时间按上海时区显示。
3. 退出后切换为 `sales-b`。确认看不到前一位销售的草稿，只能选自己的 `CUST-9D2B`。演示主管与系统管理员均没有录入权。草稿不进入工作台的模拟跟进列表、正式统计、提醒或任一检索索引。

## 存储与接口

[迁移 V9](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V9__feedback_drafts.sql) 在 PostgreSQL 复用 W2 当前账户、有效成员关系、范围和 `followup.read`，额外要求 `followup.create`。行级安全策略只允许本人查询和追加快照。主管 A1 范围不包含下属草稿，人员调组后新成员关系不能读旧草稿。

| 请求 | 行为 |
| --- | --- |
| `GET /api/v1/feedback/drafts` | 可选的本人客户引用、最新草稿摘要 |
| `GET /api/v1/feedback/drafts/{id}` | 本人草稿当前版本和完整原文 |
| `POST /api/v1/feedback/drafts` | 带 UUID 格式的 `Idempotency-Key`，新建时省略 `draftId` 和 `baseVersion`，编辑时同时提供这两项 |

[Java 服务](../../Backend/Java/insurepulse-api/src/main/java/com/insurepulse/feedback/DraftService.java) 要求 `rawMessage` 非空且最多 4,000 个 Unicode 码点，保留换行。可选字段为 `customerRef`、`productCode`、`nextAction`（最多 500 字）。客户和四种产品类别用于本机演示，尚未接入 CRM 或产品主数据。仅使用合成文本，页面提示不等于自动脱敏。

同一成员的同一请求键与相同内容返回原保存结果。Redis 仅存 10 分钟的重试标记，不存正文。标记过期或不可用时 PostgreSQL 唯一约束仍阻止重复写入。请求键复用到其他内容或并发编辑旧版返回 409。未授权客户引用和尝试附加发布状态返回 400。缺少录入权返回 403，其他销售的草稿与不存在的草稿统一返回 404。

## 验证

```powershell
./Backend/Java/insurepulse-api/dev.ps1 verify
./Backend/Python/dev.ps1 verify
pnpm --dir Frontend/insurepulse-web api:check --from-java
pnpm --dir Frontend/insurepulse-web verify
# 保持 Java 和 Vite 运行
pnpm --dir Frontend/insurepulse-web smoke:workspace
pnpm --dir Frontend/insurepulse-web smoke:feedback
```

本机通过 Java 59 项、Python 55 项、前端 13 项测试，另通过 OpenAPI 契约检查、TypeScript 检查和生产构建。[反馈浏览器验收](../../Frontend/insurepulse-web/scripts/feedback-smoke.mjs) 使用本机 Chrome 和四个 Keycloak 账号，覆盖提交成功后丢失响应、刷新恢复、编辑冲突、5 个并发重试、撤权清屏、跨账号访问及 320、390、768、1440 像素宽度。每次运行会保留一份合成草稿及其版本。未测量真实销售人员录入耗时，发布与检索的 p95 在本周后续验收。

## Day 2 跟进建议

在「销售反馈」中打开一份已保存的本人草稿，点击「生成建议」。结果展示摘要、客户阶段、意向等级、主要异议、下一步和到期时间。标记「待确认」表示缺少依据或需要人工判断。页面仅预览，重新编辑或切换草稿会清除结果。保存、发布、提醒与双索引均不会由生成建议触发。确认及修订流程见下文 Day 3。

例如，输入「客户担心续保问题，购买意向较强，希望周五前提供正式说明，下周一再次回访。」规则会建议意向 A 和保障范围异议，保留两个时间短语，留空具体到期时间。若下一步明确为「明天 14:30 电话回访」，按该草稿版本的保存时间换算上海日期，仍需人工核对。规则摘要只截取首句，最多 200 字。

### 配置

`FEEDBACK_AI_PASSWORD` 是独立的 Java → Python 服务凭据，由新环境初始化脚本生成。已有 W4 Day 1 环境如缺少该项，在仓库根目录用 PowerShell 7 执行一次。

```powershell
if (-not (Select-String -Quiet -LiteralPath .env -Pattern '^FEEDBACK_AI_PASSWORD=')) {
    $key = [Convert]::ToHexString([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    [IO.File]::AppendAllText((Resolve-Path .env), "`nFEEDBACK_AI_PASSWORD=$key`n")
}
```

Python 读取进程环境变量，其次读取仓库根目录 `.env`。模型地址、名称与密钥默认留空。

```dotenv
FEEDBACK_PROVIDER=rules
LLM_BASE_URL=
LLM_MODEL=
LLM_API_KEY=
```

- `rules` 在本机提取，不访问模型端点。需要查看页面时，按 Day 1 启动 Java 和前端，另在本机运行 `./Backend/Python/dev.ps1 ai`。只保存草稿时不需要 AI 服务。
- 需要调用模型时，填写支持 JSON 输出的兼容接口根地址（不含 `/chat/completions`）、模型标识和密钥，将 `FEEDBACK_PROVIDER` 改为 `model`，重新启动 Python。远程地址要求 HTTPS 和密钥，回环地址支持 HTTP。模型模式会把进展原文和下一步发给所配置的端点。只使用获准的服务及脱敏数据。常见号码、邮箱等检测不能覆盖所有敏感信息。
- 浏览器只调用 `POST /api/v1/feedback/drafts/{id}/versions/{version}/suggestions`，无请求正文。Java 从 PostgreSQL 读取本人最新草稿，调用前后分别复核权限和版本。内部接口只接收进展、下一步和保存时间。Java 不向 Python 传递登录令牌、客户引用、产品或账户标识。
- 缺少权限返回 403，不可见草稿返回 404，版本冲突返回 409，疑似敏感信息返回 422。服务不可达、模型配置不全、超时或输出不符合契约返回 503。原文和已保存版本保持不变。

### 离线验证

先准备 Day 1 的数据库、Redis、MinIO 及检索依赖。在仓库根目录执行以下命令，无需启动 Java、Python 或 Vite 开发服务。浏览器用例在内存中渲染真实反馈组件，使用合成的接口响应。

```powershell
./Backend/Java/insurepulse-api/dev.ps1 verify
./Backend/Python/dev.ps1 verify
pnpm --dir Frontend/insurepulse-web api:check --from-java
pnpm --dir Frontend/insurepulse-web verify
pnpm --dir Frontend/insurepulse-web smoke:suggestions
```

[共用样例](../../Backend/contracts/feedback-suggestion.json) 用于核对 Java、Python 和前端的字段约定。通过 Java 62 项、Python 81 项、前端 13 项测试，以及 Ruff、OpenAPI、TypeScript、生产构建和 Chrome 离线交互检查。模型适配器用模拟响应测试，未调用真实大模型。

## Day 3 本人确认发布

Java 启动时由 Flyway 应用 V10。沿用 Day 1 的本地启动方式和合成账号。手动核对只需 Java 和前端，生成建议时再启动 Python AI 服务。

1. 销售保存一份草稿，选择「手动核对」，或先「生成建议」再「核对建议」。核对原文和可见范围，填写摘要，按需补充阶段、意向、异议、下一步和到期时间。修改字段后需要重新勾选确认。
2. 点击「确认并发布」。原草稿从私人草稿列表移除，正式反馈保留原文。在「已发布」中选择「更正反馈」可追加新版本，「修订历史」可查看以前确认的内容。
3. 使用另一名销售验证隔离，再使用具有 A1 权限的直属主管查看下属已发布的反馈。主管不能代为更正。发布时生成本人和当时直属主管的访问授权，读取时重新检查有效成员关系、账号状态及权限。解除直属关系后，原主管的授权失效。

### 接口与事务

| 请求 | 用途 |
| --- | --- |
| `POST /api/v1/feedback/drafts/{id}/versions/{version}/publish` | 本人确认最新草稿，创建第 1 版 |
| `POST /api/v1/feedback/{id}/revisions/{version}/revise` | 基于最新正式版本追加更正 |
| `GET /api/v1/feedback` | 按确认时间倒序返回最多 50 条可见反馈，每条只显示最新版 |
| `GET /api/v1/feedback/{id}/revisions` | 按版本倒序读取单条反馈历史 |

两种写入都要求 UUID 格式的 `Idempotency-Key`、`confirmed=true` 和非空 `summary`。相同请求重试返回原结果。复用同一个键提交不同内容、使用过期版本或重复发布返回 409。疑似敏感信息返回 422。建议生成时只记录来源标识、草稿版本、规则和模型版本等元数据。采用建议发布时，服务端校验 `suggestionId` 所属草稿和版本。

发布事务写入正式反馈、访问授权和首版内容。每次插入修订都由 PostgreSQL 触发器写入审计及一条 `PENDING` 事件。事件不携带反馈正文。任一写入失败会回滚整个事务。发布成功表示数据库已提交，Worker 随后异步消费事件并更新 Milvus 和 OpenSearch。

### 验证结果

- 复用上方离线验证命令。Java 67 项、Python 82 项、前端 13 项测试通过，Ruff、OpenAPI、TypeScript 和生产构建通过。
- Spring MockMvc 使用模拟的 JWT 解码器、实际安全过滤器及 PostgreSQL，覆盖发布和更正。集成测试还覆盖权限撤销、版本冲突、重复提交和 Outbox 故障回滚。
- Chrome 离线检查覆盖 320、390、768、1440 像素宽度，使用模拟接口验证核对、失败重试和修订历史。未进行浏览器经 Keycloak 登录的在线端到端验收。
- 另用合成样例通过 Python 建议适配器实测 DeepSeek，成功获得符合契约的结构化建议。模型和密钥由本机环境提供，自动化测试无需外部模型密钥。

## Day 4 销售反馈双索引

承接 Day 3 提交 `8a17874`。[V11 迁移](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V11__feedback_dual_index.sql) 从审计记录补齐已有事件的发布人。Java 通过 [反馈任务队列](../../Backend/Java/insurepulse-api/src/main/java/com/insurepulse/feedback/FeedbackIndexQueue.java) 分发任务，[Python Worker](../../Backend/Python/insurepulse-worker/src/insurepulse_worker/feedback.py) 只通过受保护的内部接口访问任务。

### 本机使用

沿用 W3 的七项 Compose 依赖、`INGEST_WORKER_PASSWORD`、OpenSearch CA 和本地 BGE-M3。可通过根目录 `.env` 的 `BGE_M3_DIR` 指定模型目录。先启动 Java，再从仓库根目录另开终端运行以下命令。反馈索引不依赖 DeepSeek 和 Python AI 服务。

```powershell
./Backend/Python/dev.ps1 feedback
```

如只想处理一条任务，使用 `./Backend/Python/dev.ps1 feedback-once`。首次执行会按锁文件准备向量依赖。内部 POST 接口位于 `/internal/v1/ingest/feedback`，包括 `/claim`、`/{lease}/result` 和 `/{lease}/retry`。两端使用[共用契约](../../Backend/contracts/feedback-index.json)核对字段。

### 写入和失效规则

1. 任务按租户、反馈 ID 和修订号唯一确定。Java 使用行锁跳过其他进程已领取的任务，签发 5 分钟租约，在领取和回报时按发布人身份重新检查行级权限和最新修订号。清理任务只下发定位信息。
2. 两侧主键均为 `租户ID:反馈ID:修订号`。索引文本为人工核对后的摘要和下一步，标签包括产品、阶段、意向和异议。私人草稿、未确认建议、客户编号和原文独立字段不进入索引。摘要仍可能包含用户确认的原文片段。
3. `insurepulse_feedback_m3_5617a9f61b02_v1` 保存 1024 维 BGE-M3 向量及定位元数据，采用 HNSW 和 COSINE。全文索引 `insurepulse_feedback_smartcn_v1` 使用 SmartCN 和 BM25。两侧均与知识库分开。Worker 回读核对 Milvus 元数据和 OpenSearch 文档后才提交成功回报。
4. 正常流程为 `PENDING → INDEXING → READY`。单侧写入失败或回读不符时，按相同键重试，依次等待 10、20、40、80 秒。租约超时可重新领取。第 5 次写入失败后清理残留，成功清理后标为 `FAILED`。清理失败会延迟重试。
5. 更正提交后，PostgreSQL 视图 `feedback_index_ready` 立即排除旧版，新版双侧完成前该条反馈不会出现在视图中。Worker 异步按精确主键清理旧版。检索调用方应从该视图取得当前用户可见的版本清单，按清单过滤两路候选，再用当前身份复核命中项。索引返回的 ID 和版本本身不授予阅读权限。

### 验证结果

在本机依赖和模型已准备好时，复用 Day 2 的验证命令，并执行下列真实双索引检查。脚本使用随机租户及反馈 ID，结束时清理该样例的两个修订版本。

```powershell
uv --directory Backend/Python/insurepulse-worker run --offline --locked --extra vector python tests/feedback_smoke.py
```

- Java 72 项、Python 94 项、前端 13 项全部通过，另通过 Ruff、OpenAPI、TypeScript、生产构建和离线 Chrome 交互检查。
- Spring 安全过滤器与 PostgreSQL 验证内部认证、版本绑定、权限撤销、租约回收、重试上限和旧版失效。Python 故障用例覆盖单侧失败、回读不符及清理不完整。
- 本机 GPU 实测 BGE-M3、Milvus 和 OpenSearch。两路召回指定版本，重复写入及重复清理均通过，跨租户、空授权和错误版本均无命中。该小样本只验证功能。Day 5 验证前端发布状态、带登录身份的完整流程和检索延迟。

## Day 5 发布状态与端到端验收

承接 [Day 4 提交](https://github.com/SUPERB1538/SalesPulse/commit/ba4f7186b3e0a3852b44ca2b8934ae3ac69ccdc9)。Java 启动时运行 [V12 迁移](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V12__feedback_index_progress.sql)。已发布列表会显示「等待索引」「索引中」「等待重试」「可检索」或「暂不可检索」。有任务在处理时，前台每 3 秒刷新一次，其他情况下每 30 秒刷新一次，也可手动刷新。失败时原记录仍可阅读，无需重复发布。历史记录标明已被更正版替代的版本。

### 授权边界

- 发布和更正返回写入时的回执。相同幂等键重放仍返回原回执。查询列表或版本历史时，`indexState` 反映实时进度，`indexedAt` 记录双索引完成时间。主管只可查询当前获准的直属下属反馈，不能读取活动租约。
- `GET /api/v1/feedback/indexed` 通过 PostgreSQL 的 `feedback_index_ready` 视图返回可见且可检索的反馈 ID 和修订号，每页最多 50 条，后续用 `?after={id}` 传入上页最后一个 ID。只使用当前身份的租户和授权清单过滤 Milvus 和 OpenSearch。
- `GET /api/v1/feedback/{id}/revisions/{revision}/evidence` 在读取命中内容时重新检查权限、当前版本和双侧完成状态。未授权、已更正或尚未完成索引的版本均返回 404。即使刚获得过授权清单，也不能绕过这一步。

### 隔离验收

准备 W2 的本机 Keycloak 测试账号、七项 Compose 依赖、Chrome、已缓存的 [Worker 与 AI 向量依赖](week-05.md#本机启动)、本地 BGE-M3 和 OpenSearch CA。W5 Day 4 起，测试浏览器会将登录回调映射到随机端口。在仓库根目录用 PowerShell 7 执行以下命令。

```powershell
./Backend/Java/insurepulse-api/dev.ps1 feedback-e2e
```

脚本创建随机命名的临时 PostgreSQL 数据库并应用全部迁移，在随机端口运行 Spring 测试实例。[浏览器验收](../../Frontend/insurepulse-web/scripts/publication-smoke.mjs) 在 Chrome 中加载生产构建，回调监听器只接收本机登录跳转。四个独立会话使用真实 Keycloak 登录，手动核对并发布合成反馈。[验收 Worker](../../Backend/Python/insurepulse-worker/tests/feedback_acceptance.py) 通过实际内部接口领取任务、写入并回读两侧索引，按精确主键清理本次样例。脚本结束时释放临时数据库和回调端口。全程无需启动开发服务或调用外部大模型。

### 本机结果

| 测量区间 | 样本 | P95 |
| --- | ---: | ---: |
| 已保存草稿从提交确认到收到 HTTP 回执 | 20 | 32 ms |
| PostgreSQL 确认时间到双索引成功回报时间，含排队 | 20 | 3,066 ms |
| 获取授权清单、编码查询、两路召回和 Java 证据复核 | 20 | 328 ms |

连续发布 20 条合成反馈，使用已预热的本机 GPU 和单个 Worker。检索时在 22 条当前可见记录中交替使用两条查询，两个引擎的首条命中都与预期版本一致。P95 取 20 个值升序排列的第 19 个。数据不含模型冷启动或人工填写时间，只反映本机小样本。

首次连续发布时，部分任务排队超过 40 秒。任务领取 SQL 展开多层行级权限条件后，即时编译增加了单条处理时间。仅在任务事务内使用 `SET LOCAL jit = off` 后，同等负载通过验收，不改变全局 PostgreSQL 配置或行级权限。

- 两名销售互不可见，主管不能读取私人草稿或代改正式反馈，可读取两名直属销售确认的内容。管理员无客户反馈权限。更正后，旧版本的证据请求返回 404。
- Java 常规测试 74 项、Python 94 项、前端 13 项，以及独立端到端验收 1 项通过。另通过 OpenAPI、TypeScript、生产构建、Ruff 和四档页面宽度的离线 Chrome 测试。
