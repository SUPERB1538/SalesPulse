# W3 部门知识库

依据「开发计划」中含 Redis 的单人 MVP 时间表第 2 页和产品设计 V2.0 §4.3、§8.5、§11。承接 [W2 身份与权限](week-02.md)，从 `feature/w2-identity` 的 `eb3fc59` 开始。原计划按周验收，下表为本周建议执行顺序。

| 进度 | 工作 | 验收 |
| --- | --- | --- |
| Day 1 已完成 | Java 受控上传、MinIO 隔离区、PostgreSQL 不可变版本、文档 ACL、列表 API | 两版原文可分别读回，重复请求不新增版本，未授权账户不可见 |
| Day 2 已完成 | 接入扫描和受控任务领取，Python 解析 PDF、DOCX、TXT | 扫描失败不得解析，保留页码、段落、来源和版本 |
| Day 3 已完成 | 分块、继承权限，BGE-M3 生成 1024 维向量，写入 Milvus HNSW | 语义召回可定位原文 |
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
- 所有新版本先进入 `PENDING_SCAN`。格式初检不能代替病毒扫描。后续扫描通过后仍需按版本核对生效期、复核和发布状态，不能直接用最新上传版本作为问答证据。

## Day 2 扫描、任务领取与解析

### 本地运行

先完成 Day 1 环境初始化。七项 Compose 服务保持不变。额外的本机扫描器仅在处理文档时需要，Java 通过 [ClamAV INSTREAM](https://docs.clamav.net/manual/Usage/ClamdProtocol.html) 在回环地址提交字节流。扫描器默认端口为 3310，可用 `CLAMD_PORT` 覆盖。不要将该端口对外开放。

新环境的 `New-LocalEnv.ps1` 会为 Java 和 Worker 生成共用的 `INGEST_WORKER_PASSWORD`。从 Day 1 升级时，若根目录 `.env` 尚无此项，在仓库根目录用 PowerShell 7 执行一次。已有凭据时保留原值。此凭据不得进入前端或版本库。

```powershell
if (-not (Select-String -Quiet -LiteralPath .env -Pattern '^INGEST_WORKER_PASSWORD=')) {
    $token = [Convert]::ToHexString([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    [IO.File]::AppendAllText((Resolve-Path .env), "`nINGEST_WORKER_PASSWORD=$token`n")
}
.\Backend\Python\dev.ps1 sync
```

已有本机 clamd 时直接使用。也可在单独终端运行 [ClamAV 官方镜像](https://docs.clamav.net/manual/Installing/Docker.html)，等待扫描器就绪。以下各命令分别占用一个终端，Ctrl+C 停止。生产部署需要单独管理病毒库更新、最小权限及解析进程隔离。

```powershell
docker run --rm --name SalesPulse-scan -p 127.0.0.1:3310:3310 clamav/clamav:stable
```

```powershell
.\Backend\Java\insurepulse-api\dev.ps1 run
```

```powershell
.\Backend\Python\dev.ps1 worker
```

单次轮询可使用 `dev.ps1 ingest-once`。保留 5173 端口给 Chrome 回调，另开终端执行以下命令。端到端验收需要本机四个账号、Java、Worker、扫描器及 W3 存储服务。脚本生成合成 PDF、DOCX、TXT，经身份验证上传，核对各自 SHA-256 和最终状态。演示文件保留在本机库中，重复上传使用内容哈希构造的幂等键。

```powershell
.\Backend\Java\insurepulse-api\dev.ps1 verify
.\Backend\Python\dev.ps1 verify
pnpm --dir Frontend/insurepulse-web api:check --from-java
pnpm --dir Frontend/insurepulse-web verify
pnpm --dir Frontend/insurepulse-web smoke:ingest
```

### 授权和状态

- [V5 迁移](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V5__document_ingest_leases.sql) 保留原有任务。Java 是唯一写入业务库的服务。内部接口用 `X-Worker-Key` 认证，密钥缺失或不足 32 字节时拒绝请求。普通用户令牌不能调用。Worker 不接收对象桶、对象路径或数据库连接信息。
- `POST /internal/v1/ingest/claim` 用行锁和 `SKIP LOCKED` 领取单个任务。Java 绑定上传者，检查部门、当前上传授权、文档 ACL 和版本，读取 MinIO 并复核字节数和 SHA-256。扫描通过后再次检查授权及版本，返回二进制原件、租约、来源 ID、版本、类型和哈希。
- `POST /internal/v1/ingest/{lease}/result` 只接受当前租约。Java 再次核对权限和版本。提交成功后清除租约，过期、重复或已撤权的回报返回 409。两阶段租约分别为 2 分钟。超时回收后重新扫描，连续五次租约未完成后转入 FAILED。
- 原件、扫描和网络操作均在数据库事务外执行。存储或扫描服务故障时任务回到 PENDING_SCAN，30 秒后重试。检测命中或完整性不符转入 REJECTED，原件留在隔离桶，不交付给解析进程。旧版本转入 SUPERSEDED，上传授权失效转入 ACCESS_REVOKED。
- 正常流程为 `PENDING_SCAN → SCANNING → PARSING → PARSED`。结果与租户、文档和版本绑定，按顺序存入 `document_ingest.parts`。普通文档接口仅返回状态和元数据。PARSED 仅代表解析成功，发布和索引仍需后续步骤。

### 解析结果

[Python 解析器](../../Backend/Python/insurepulse-worker/src/insurepulse_worker/parser.py) 在独立子进程中运行。原件经标准输入传递，子进程环境只保留必要的系统变量。超时 45 秒，最多 500 页 PDF、4,000 段和 100 万 UTF-16 代码单元。Linux 另设地址空间上限。此开发配置仍共享本机文件系统，不能替代生产沙箱。

| 格式 | 保留信息 | 限制 |
| --- | --- | --- |
| PDF | 物理页码从 1 开始，按提取文本行顺序编号 | 加密、空白页或仅图片页进入 NEEDS_REVIEW，暂未接 OCR |
| DOCX | 正文段落、标题和表格行，单元格以制表符分隔 | 无稳定物理页码，page 为空。拒绝宏、DTD 和实体声明 |
| TXT | UTF-8 文本，支持 BOM，按非空行编号 | 无物理页码，page 为空 |

空内容或超出文本上限进入 NEEDS_REVIEW，损坏或无法读取的文档进入 PARSE_FAILED。两者均不保留部分提取结果。后续分块需沿用来源版本和页段定位，重新确认可见范围。

## Day 3 分块、BGE-M3 与 Milvus

本日从 Day 2 的 `c9e35fb` 继续。已有 PARSED 版本可以直接向量化，不必再次上传或扫描。Java 管理任务和可读原文，Python 通过内部接口领取已授权的解析结果并生成向量。现有七个 Compose 服务保持不变。

### 本机启动与验收

沿用 Day 2 的 `INGEST_WORKER_PASSWORD` 和本机 Milvus 配置。从仓库根目录执行。首次使用先准备 Worker 依赖与模型。本机已有完整模型时，`model` 只校验文件。若在其他目录准备了相同版本，可设置进程变量 `BGE_M3_DIR`。

```powershell
.\Backend\Python\dev.ps1 sync
.\Backend\Python\dev.ps1 model
.\Backend\Java\insurepulse-api\dev.ps1 run
```

另开终端运行向量任务。首次使用自动按锁文件安装 `vector` 可选依赖。Windows x64 使用 [PyTorch 2.11.0 CUDA 12.8](https://pytorch.org/get-started/previous-versions/) 和 FlagEmbedding 1.4.2。检测到 CUDA 后使用 GPU 和 FP16，可设置进程变量 `BGE_DEVICE=cpu` 强制使用 CPU。普通解析、单元测试及 CI 不需要加载模型。

```powershell
.\Backend\Python\dev.ps1 vectors
```

`vectors` 和 `worker` 是同一 Worker 工程的两个启动模式。前者持续处理向量，后者执行 Day 2 的原件扫描交接和解析。单次轮询可用 `vector-once`。新环境先按 Day 2 准备演示数据并运行 `smoke:ingest`。只处理已有的已解析样例时，无需启动扫描器。等向量任务完成后，保持 Java 运行，留出 5173 端口，在另一终端执行以下命令。

```powershell
pnpm --dir Frontend/insurepulse-web smoke:vectors
```

该命令用 Chrome 逐一登录四个本机账户。仅将主管可见的演示文档 ID 和版本用于检索过滤，检查所有六个分块、三条问题的首条命中、原始页段和越权过滤。结束后可用 Ctrl+C 停止本次启动的进程。

### 实现和边界

- [V6 迁移](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V6__document_vectors.sql) 为任务增加独立的 `vector_state`。只有解析状态为 PARSED 且是最新上传版时才可处理。向量状态依次为 PENDING、EMBEDDING、VECTORIZED。旧版或撤权任务在复核时转为 SKIPPED。租约 15 分钟，写入失败延迟 30 秒重试，最多尝试 5 次。
- [Java 任务服务](../../Backend/Java/insurepulse-api/src/main/java/com/insurepulse/knowledge/VectorQueue.java) 在领取及完成时绑定上传者，复核知识库、上传动作、对象 ACL 及版本。内部 POST 接口位于 `/internal/v1/ingest/vectors` 下，包括 `/claim`、`/{lease}/result` 和 `/{lease}/retry`，与 Day 2 共用服务认证。Java 校验分块完整且连续，按原始解析数据重建正文。表 `document_chunk` 的实时 RLS 继承文档授权和拒绝规则。
- [分块器](../../Backend/Python/insurepulse-worker/src/insurepulse_worker/chunks.py) 按页、标题和表格行划分，每块最多 512 个 Unicode 码点。超长段落优先按句末切分。段号从 1 开始，字符偏移从 0 开始且不含结束位置。表格行嵌入时附带同页最近的非表格段落末尾最多 128 字，不改变原文、分块边界或引用定位。
- [模型](https://huggingface.co/BAAI/bge-m3/tree/5617a9f61b028005a4858fdac845db406aefb181) 锁定修订 `5617a9f61b028005a4858fdac845db406aefb181`，启动校验八个文件的 SHA-256。默认目录 `.local/bge-m3` 被 Git 忽略。只在本机推理，向量经有限值、维度及归一化检查。
- [Milvus 写入](../../Backend/Python/insurepulse-worker/src/insurepulse_worker/vectors.py) 使用集合 `insurepulse_documents_m3_5617a9f61b02_v1`，1024 维 FLOAT_VECTOR，[HNSW](https://milvus.io/docs/hnsw.md) 使用 COSINE、M=16、efConstruction=200。分块键为 `租户ID:文档ID:版本号:块序号`。相同版本重试按键 upsert，Day 4 全文索引应复用同一个键。
- Milvus 只存向量和定位、权限标识，查询须限定租户、知识库、模型及授权版本集合。写入后若 Java 拒绝回报，派生向量可能暂时留在集合，不能据此显示正文。正式引用前还需实时复核 ACL、发布状态和生效期。VECTORIZED 仅代表向量侧完成，双索引确认及旧向量清理留给 Day 4。

### 本机验收记录

本次使用 RTX 5060。四份合成文档共生成六个分块，旧版 sample.txt 未入库。以下为小样本定位回归，不能据此评估全量文档的检索准确率或索引性能。

| 测试问题 | 首条命中 | 定位 |
| --- | --- | --- |
| 保费多久交一次？ | demo.docx 缴费表格 | 第 3 段，块 2 |
| What does the policy exclude? | demo.pdf 除外责任 | 第 2 页，块 2 |
| 保险保障有多长时间？ | demo.docx 保障期限 | 第 1–2 段，块 1 |

错误租户、错误知识库、已被替代的版本没有返回结果。验证覆盖权限撤销、过期租约、重复回报、异常向量、部分写入和幂等重试。
