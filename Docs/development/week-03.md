# W3 部门知识库

依据「开发计划」中含 Redis 的单人 MVP 时间表第 2 页和产品设计 V2.0 §4.3、§8.5、§11。承接 [W2 身份与权限](week-02.md)，从 `feature/w2-identity` 的 `eb3fc59` 开始。原计划按周验收，下表为本周建议执行顺序。

| 进度 | 工作 | 验收 |
| --- | --- | --- |
| Day 1 已完成 | Java 受控上传、MinIO 隔离区、PostgreSQL 不可变版本、文档 ACL、列表 API | 两版原文可分别读回，重复请求不新增版本，未授权账户不可见 |
| Day 2 | 接入扫描和受控任务领取，Python 解析 PDF、DOCX、TXT | 扫描失败不得解析，保留页码、段落、来源和版本 |
| Day 3 | 分块、继承权限，BGE-M3 生成 1024 维向量，写入 Milvus HNSW | 语义召回可定位原文 |
| Day 4 | OpenSearch BM25 + SmartCN，双索引完成确认、复核发布和版本切换 | 同一来源、版本和块 ID，过期、撤回、未授权结果不可用 |
| Day 5 | React 上传与列表、获准原件下载、双路检索验收 | 登录上传一份脱敏说明书，两侧均可召回，越权或旧版本不可见 |

## Day 1 复现

从仓库根目录执行。全新环境先按[环境说明](environment.md)准备本机凭据及前端依赖，按 [W2 Day 1](week-02.md) 准备 Keycloak 测试身份。保留已有数据卷和本机 `.env`。

```powershell
docker compose up -d --wait --wait-timeout 180 postgres redis keycloak minio
.\Backend\Java\insurepulse-api\dev.ps1 verify
.\Backend\Java\insurepulse-api\dev.ps1 run -SeedAccounts
```

首次安装或从 W2 升级时运行一次带 `-SeedAccounts` 的命令。之后可直接 `run`。普通启动只执行待应用的 Flyway 迁移。Java 保持运行，另开终端执行以下命令，暂时留出 5173 端口。

```powershell
pnpm --dir Frontend/insurepulse-web api:check --from-java
pnpm --dir Frontend/insurepulse-web verify
pnpm --dir Frontend/insurepulse-web smoke:knowledge
```

Java 集成测试用临时租户读回两版原件，事务回滚后检查对象已清理。浏览器验收使用 Chrome 和 Keycloak 登录，在本机演示库保留一份 `sample.txt` 及两个版本，固定幂等键便于反复执行。脚本同时回归 W2 登录、团队范围与跟进记录。完成后可用 Ctrl+C 停止 API。

| 本机身份 | 库级授权 | 样例文件 |
| --- | --- | --- |
| lead-c | 具备上传动作并获本库上传授权 | 创建、查看、追加版本 |
| sales-a | 获本库只读授权 | 未获对象授权，看不到文件，上传返回 403 |
| sales-b | 无本库授权 | 不显示库，直接访问返回 404 |
| admin-d | 系统管理，无本库授权 | 不显示库，直接访问返回 404 |

这些是本机演示授权。主管角色或客户 A1 范围本身不能授予上传权。服务端从 JWT 的签发者与主体解析账户，在事务内绑定身份。库访问要求有效账户、同部门有效团队归属、角色动作和有效库成员授权。文档元数据仅所有者或显式允许的账户可见，拒绝优先，追加版本仅限有上传权限的所有者。修改角色、成员及 ACL 后从 PostgreSQL 重新判权。W3 Day 1 没有将访问决定缓存在 Redis。

## API 与数据约束

[Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html) 中使用 Bearer 访问令牌。下表路径相对 `/api/v1/knowledge-bases`。列表每页最多 50 条，用末条记录的相应字段继续请求。

| 方法 | 路径 | 结果 |
| --- | --- | --- |
| GET | 基础路径 | 当前账户可见的部门库及 canUpload |
| GET | `/{baseId}/documents?after={documentId}` | 按 UUID 排序，每份可见文档的最新上传版本 |
| POST | `/{baseId}/documents` | 新建逻辑文档，登记第 1 版 |
| GET | `/{baseId}/documents/{documentId}/versions?before={version}` | 按版本号倒序列出历史 |
| POST | `/{baseId}/documents/{documentId}/versions` | 在同一逻辑文档下追加一版 |

两条 POST 均以 `multipart/form-data` 的 `file` 字段上传，并传入 `Idempotency-Key` 请求头。键按租户与上传者隔离，使用 1–128 个字母、数字、点、下划线、冒号或连字符。相同目标、文件名和 SHA-256 重试返回原版本，键冲突返回 409。首次查询省略游标。缺失或无效令牌返回 401，账户或操作无权返回 403，资源不存在或不可见统一返回 404。

- 单文件上限 10 MiB，允许 UTF-8 TXT、PDF 和 DOCX。检查文件名、文件特征、ZIP 展开总量及常见宏文件。空文件返回 400，超限返回 413，不支持的格式返回 415。仅使用合成或脱敏材料。
- [V4 迁移](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V4__department_documents.sql) 通过租户复合外键、连续版本约束和强制 RLS 保护文档、版本和待处理任务。原始文件名只存于数据库，对象键由服务端生成。返回值不含桶、对象键、直链或凭据。
- Java 默认使用本机 MinIO S3 端口和 Compose 凭据，首次上传创建独立的 `insurepulse-quarantine` 桶。可用 `MINIO_ENDPOINT`、`MINIO_DOCUMENT_BUCKET`、`MINIO_ACCESS_KEY`、`MINIO_SECRET_KEY` 覆盖。独立环境使用仅可访问专用桶的凭据，预建私有桶。不要复用 Milvus 的桶。
- 存储故障返回 503，业务事务回滚。确认回滚时补偿删除本次对象，提交结果未知或删除失败时记录对象键供核对。进程异常退出仍需对账。当前通过独立对象键及只增版本保存历史，尚未部署桶级对象锁。
- 所有新版本进入 `PENDING_SCAN`。格式初检不能代替病毒扫描。当前只提供元数据查询，未开放隔离原件下载、解析、发布或检索。后续扫描通过后仍需按版本核对生效期、复核和发布状态，不能直接用最新上传版本作为问答证据。
