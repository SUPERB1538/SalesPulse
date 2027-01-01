# SalesPulse

**保脉 InsurePulse** 是面向保险销售团队的实时反馈助手。第一版面向单个部门，销售人员可记录客户反馈、确认 AI 提取的要点，并在权限范围内查询带出处的答案。

**当前进度**　[W5 Day 4 带引用的回答与 SSE](Docs/development/week-05.md#day-4-带引用的回答与-sse) 已完成。Java 复核当前权限和原句后分段推送回答，支持拒答、超时降级与按账户限流。问答默认展示资料，启用模型需在 Python 环境显式设置 `QA_PROVIDER=model`。聊天页面与证据面板安排在 Day 5。

[W5 Day 3 混合检索与证据复核](Docs/development/week-05.md#day-3-混合检索与证据复核) 已完成。FastAPI 按会话授权检索文档和反馈，融合 Milvus 与 OpenSearch 排名，再由 Java 回查当前证据。使用 `./Backend/Python/dev.ps1 qa` 启动带向量依赖的 AI 服务。

[W5 Day 2 内部问答工具](Docs/development/week-05.md#day-2-内部问答工具) 已完成。Java 按会话和实时权限提供检索范围、最新反馈、反馈证据和生效文档片段。已有环境需补齐服务端凭据 `QA_TOOL_PASSWORD`。

[W5 Day 1 独立问答](Docs/development/week-05.md) 已完成。登录默认进入「问保脉」，可新建和切换私人对话、绑定授权知识库及核对当前范围。

[W4 Day 5 发布状态与端到端验收](Docs/development/week-04.md#day-5-发布状态与端到端验收) 已完成。销售与主管可查看获准反馈的索引进度，检索命中须重新核对权限和版本。四个本机 Keycloak 账号已通过发布、修订、双路召回和权限隔离验收。

[W4 Day 4 销售反馈双索引](Docs/development/week-04.md#day-4-销售反馈双索引) 已接入本地 BGE-M3、Milvus 和 OpenSearch。Worker 对已确认版本进行双侧写入与回读，失败时重试。更正后旧版立即退出可检索范围。

[W4 Day 3 本人确认发布](Docs/development/week-04.md#day-3-本人确认发布) 支持销售本人手动核对或参考建议发布反馈、追加更正和查看修订历史。授权直属主管可查看已发布反馈。每次确认都在同一事务内写入审计和待索引事件。

[W4 Day 2 跟进建议](Docs/development/week-04.md#day-2-跟进建议) 支持从已保存的本人草稿生成结构化预览。默认在本地按规则提取，模型参数留空。生成前后复核权限和版本，建议不覆盖原文。

[W4 Day 1 销售反馈](Docs/development/week-04.md) 已支持快速录入、本人草稿保存与继续编辑、版本冲突检查和幂等重试。升级 W3 演示库时运行一次 `./Backend/Java/insurepulse-api/dev.ps1 run -SeedAccounts`，补齐销售账号的合成客户引用。草稿仅本人可见。

[W3 Day 5 部门知识库](Docs/development/week-03.md) 已支持受控上传、版本与权限查询、病毒扫描、PDF/DOCX/TXT 解析、分块、Milvus 向量检索和 OpenSearch 中文全文检索。在工作台可以上传、查阅版本历史、提交独立复核、发布、撤回以及下载获准的生效版原件。[W2 工作台](Docs/development/week-02.md) 仍可使用四个 Keycloak 账号登录。首次准备或从 W2 升级演示数据时运行 `./Backend/Java/insurepulse-api/dev.ps1 run -SeedAccounts`。

## 启动本地基础设施

首次使用先按[开发环境说明](Docs/development/environment.md)准备镜像和本地凭据。已有 `.env` 时，在仓库根目录运行以下命令。

```powershell
docker compose up -d --wait --wait-timeout 180
docker compose ps
```

[compose.yaml](compose.yaml) 分别运行 PostgreSQL、Redis、Keycloak、etcd、MinIO、Milvus 和 OpenSearch。容器名称均以 `SalesPulse-` 开头，预期七项均为 `healthy`。使用 `docker compose stop` 停止服务并保留数据。

## 启动 Java API

在仓库根目录运行 `.\Backend\Java\insurepulse-api\dev.ps1 run`。启动前确保 PostgreSQL 和 Redis 已就绪。默认访问 [健康检查](http://127.0.0.1:8080/actuator/health) 和 [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html)。

运行 `.\Backend\Java\insurepulse-api\dev.ps1 verify` 可执行真实数据库与 MinIO 集成测试并打包，需同时启动 MinIO。详见[后端运行与测试说明](Docs/development/environment.md#java-后端)。

## 启动 Python AI 和 Worker

在基础服务就绪后运行 `.\Backend\Python\dev.ps1 sync`，再执行 `.\Backend\Python\dev.ps1 verify` 验证测试和检索连接。分别在两个 PowerShell 终端中运行以下命令。

```powershell
.\Backend\Python\dev.ps1 ai
```

```powershell
.\Backend\Python\dev.ps1 worker
```

查看 [AI 就绪状态](http://127.0.0.1:8000/health/readiness) 或 [API 文档](http://127.0.0.1:8000/docs)。Worker 在后台检查检索依赖并领取扫描通过的文档，不占用 HTTP 端口。首次运行或从 Day 1 升级时，按 [W3 扫描与解析](Docs/development/week-03.md#day-2-扫描任务领取与解析) 配置本机扫描器和服务凭据。向量化时先执行 `./Backend/Python/dev.ps1 model`，再单独运行 `./Backend/Python/dev.ps1 vectors`。另开终端执行 `./Backend/Python/dev.ps1 search`，按 [Day 4 验收说明](Docs/development/week-03.md#day-4-双索引与发布) 验证发布和撤回。更多说明见 [Python 开发与测试](Docs/development/environment.md#python-ai-与-worker)。

## 启动 React 前端

工作台需要 Java API 和 Keycloak，完整服务监控还需要 Python AI。在仓库根目录执行以下命令。

```powershell
pnpm --dir Frontend/insurepulse-web install --frozen-lockfile
pnpm --dir Frontend/insurepulse-web dev
```

打开[问保脉](http://127.0.0.1:5173/ask)使用企业账号登录。原[工作台](http://127.0.0.1:5173/workspace)仍可查看团队和跟进记录。选择[部门知识库](http://127.0.0.1:5173/knowledge)管理资料，详见 [W3 整周验收](Docs/development/week-03.md#day-5-知识库页面与原件下载)。进入[服务监控](http://127.0.0.1:5173/monitor)查看三端状态和本次会话记录。运行 `pnpm --dir Frontend/insurepulse-web verify` 验证契约、单元测试、类型及构建。详见[三端联调与 CI](Docs/development/environment.md#react-前端与三端联调)。

## MVP 范围

- 保存销售反馈原文和人工确认的结构化信息。
- 将反馈和知识库文档同步到向量与全文索引。问答展示可访问的出处，证据不足时明确拒答。
- 按账户权限查询最新业务数据、统计和导出 Excel，记录关键操作，支持失败重试与索引重建。

## 仓库布局

[SalesPulse](https://github.com/SUPERB1538/SalesPulse) 采用单仓多应用结构。下表列出当前目录和应用规划。

| 目录 | 计划内容 |
| --- | --- |
| [Backend/Java/insurepulse-api](Backend/Java/insurepulse-api) | Spring Boot 业务 API |
| [Backend/Python/insurepulse-ai](Backend/Python/insurepulse-ai) | FastAPI 内部服务 |
| [Backend/Python/insurepulse-worker](Backend/Python/insurepulse-worker) | 后台任务进程 |
| [Backend/Python/insurepulse-search](Backend/Python/insurepulse-search) | 共用的检索客户端与连接检查 |
| [Frontend/insurepulse-web](Frontend/insurepulse-web) | React、TypeScript、Vite 和 Ant Design |
| `Deploy/docker/` | SmartCN 镜像构建文件 |
| `Deploy/config/` | 本地配置生成及数据库初始化脚本 |
| `Docs/` | [开发环境与端口](Docs/development/environment.md) · [架构与数据流](Docs/architecture/overview.md) |

开发使用 JDK 17、Python 3.12、Node.js 26.15.1、pnpm 12.30.1 和 Docker Compose。先按环境文档核对工具及端口。根目录的 [环境变量模板](.env.example) 仅列出本地开发所需的配置，凭据留空。

## 按周开发

每周使用一个独立的开发对话窗口，同一周的任务在该窗口内继续。开始新一周时，先核对「开发计划」中含 Redis 的最新版时间表、上一周的验收记录与实际 Git 状态。按周目标拆分每日任务，分别记录已验证的行为和待完成事项。

## 命名与协作

- 产品使用 `InsurePulse`，Compose 项目名为 `salespulse`，PostgreSQL 业务库、Keycloak Realm 均为 `insurepulse`，Redis 键以 `insurepulse:` 开头。开发版本为 `0.1.0-SNAPSHOT`，首个发布标签为 `v0.1.0`。
- Java 根包为 `com.insurepulse`，子包全小写。Java 和 Python 类、React 组件用 PascalCase，Java 方法和 TypeScript 变量用 camelCase。
- Python 模块、函数、数据库表和字段用 snake_case。API 路径和容器服务名用 kebab-case，环境变量用大写下划线。
- `main` 为稳定分支。功能用 `feature/*`，修复用 `fix/*`，发布准备按需使用 `release/*`。提交遵循 Conventional Commits，例如 `docs: describe feedback flow`。
- [GitHub Actions](.github/workflows/ci.yml) 在面向 `main` 的拉取请求和推送时运行 Compose 校验、Java 集成测试、Python 测试、契约检查及前端构建。
- 提交前检查暂存差异。只提交脱敏样例，客户资料、真实配置、模型权重和本地运行数据不得入库。
