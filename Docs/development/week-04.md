# W4 销售反馈与消息双索引

承接 [W3 Day 5](week-03.md) 的 `101d433`。含 Redis 的单人 MVP 时间表第 2 页按周验收，以下是结合产品设计 V2.0 §4.2 和 §8.2 拆分的日程。

| 进度 | 工作 | 验收 |
| --- | --- | --- |
| Day 1 已完成 | 快速录入与私人草稿 | 保存、回读、编辑、并发重试和账户隔离 |
| Day 2 已完成 | Python 生成结构化建议，Java 复查权限和版本，React 展示预览 | 低确定度字段标为待确认，原文保持不变 |
| Day 3 计划 | 本人确认发布 | Java 事务写入正式反馈、修订、ACL、审计和 Outbox，拒绝非法状态变更 |
| Day 4 计划 | Worker 写入 Milvus 和 OpenSearch | 只索引已确认版本，能重试并排除过期版本 |
| Day 5 计划 | 发布状态与端到端验收 | 两名销售互不可见，主管见直属下属已确认记录，验证双路召回及延迟 |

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

在「销售反馈」中打开一份已保存的本人草稿，点击「生成建议」。结果展示摘要、客户阶段、意向等级、主要异议、下一步和到期时间。标记「待确认」表示缺少依据或需要人工判断。页面仅预览，重新编辑或切换草稿会清除结果。保存、发布、提醒与双索引均不会由生成建议触发。确认及修订流程安排在 Day 3。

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
