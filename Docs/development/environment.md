# 本地开发环境

## 工具与版本

以下为 2026-12-24 在 Windows 上核对的结果。应用依赖是建项时的选型。

| 用途 | 本机已验证 | 工程约定 |
| --- | --- | --- |
| 版本控制 | Git 2.50.1.windows.1 | UTF-8，默认 LF，Windows 脚本 CRLF |
| Java | Temurin 17.0.21.1，Maven 3.10.3 | Spring Boot 4.2.1、JDK 17 和 Maven Wrapper 3.9.16 |
| Python | CPython 3.12.16，uv 0.14.0 | AI 和 Worker 使用独立的 uv 虚拟环境和锁文件 |
| 前端 | Node.js 26.15.1，pnpm 12.30.1 | 沿用本机版本。采用 React 19、TypeScript 5、Ant Design 5 和 Vite，提交 pnpm-lock.yaml |
| 容器 | Docker CLI 29.10.2，Compose v5.8.1 | 使用 Linux 容器，Compose 项目名为 salespulse |

Spring Boot 按 [4.2 系列系统要求](https://docs.spring.io/spring-boot/4.2/system-requirements.html) 选择，兼容项目的 JDK 17 和 Maven 3.9.x。后端使用项目内的 Wrapper，系统 Maven 版本不影响构建。

### PowerShell 复查

在当前终端指定已安装的 JDK 17 根目录，关闭终端后恢复原设置。IDE 的项目 SDK 和 Maven 运行时也应选用同一 JDK。

```powershell
$env:JAVA_HOME = Read-Host '输入 JDK 17 根目录（不含 bin）'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
java -version
javac -version
mvn.cmd -version
```

三条命令的 Java 主版本均应为 17。运行后端的 `dev.ps1` 时无需手动切换。Python 解释器由 uv 管理，可独立于系统默认 Python 定位。

```powershell
$python = uv python find 3.12 --offline --no-python-downloads
if ($python) { & $python --version }
uv --version
node --version
pnpm --version
docker --version
docker compose version
```

## 本地镜像清单

下表是本机现有镜像的 SHA-256 摘要。主版本标签可能变化，复现时用摘要核对。SmartCN 镜像为本地构建，其他机器需要单独构建或导入。

| 镜像标签 | 摘要 |
| --- | --- |
| `postgres:17` | `sha256:00bac32e99d4924150fa2a55aa5ae7ef0cea493b04f9484af55219ca20152a57` |
| `redis:8` | `sha256:1a83f8503a70bf0197c8a1dbf96a12ade5954714e9170955cc6e9159431b7a71` |
| `quay.io/keycloak/keycloak:26.0.0` | `sha256:db0d0f2c2eee8618a37a50e04affb69823e56687b4d1b676a847a4b85de62178` |
| `milvusdb/milvus:v2.6.27` | `sha256:396499822afda0f4cc95190df016370a73e6c977fd9a4e71db23d5d21ab178da` |
| `quay.io/coreos/etcd:v3.5.25` | `sha256:52f17f7e56e4f7239f0320dbfcbcc24721163d7d78ae710b466af3254ccf6366` |
| `milvusdb/minio:RELEASE.2024-12-18T13-15-44Z` | `sha256:1dce27c494a16bae114774f1cec295493f3613142713130c2d22dd5696be6ad3` |
| `insurepulse-opensearch:3.10.1-smartcn` | `sha256:169be5520f74dcb2a313a03194e27f36eafe236a309620976587d120da3909ac` |

## 端口与访问地址

宿主机端口绑定到 `127.0.0.1`。前端地址为 `http://127.0.0.1:5173`，业务 API 地址为 `http://127.0.0.1:8080`。容器互访使用 Compose 服务名和容器端口。

| 服务 | 应用或容器端口 | 宿主机端口 | 模板变量 |
| --- | ---: | ---: | --- |
| React / Vite | 5173 | 5173 | WEB_PORT |
| Java API | 8080 | 8080 | API_PORT |
| Python AI | 8000 | 8000 | AI_PORT |
| Python Worker | 无 | 无 | 无 |
| PostgreSQL | 5432 | 5432 | POSTGRES_PORT |
| Redis | 6379 | 6379 | REDIS_PORT |
| Keycloak | 8080 | 8081 | KEYCLOAK_PORT |
| MinIO API | 9000 | 9000 | MINIO_API_PORT |
| MinIO Console | 9001 | 9001 | MINIO_CONSOLE_PORT |
| Milvus | 19530 | 19530 | MILVUS_PORT |
| Milvus 健康检查 | 9091 | 9091 | MILVUS_HEALTH_PORT |
| OpenSearch | 9200 | 9200 | OPENSEARCH_PORT |
| etcd | 2379 | 仅容器网络 | 无 |

运行以下命令可检查本机端口占用。Docker 运行后，映射的端口会由 Docker 监听。

```powershell
Get-NetTCPConnection -State Listen |
    Where-Object LocalPort -in 5173,8080,8000,5432,6379,8081,9000,9001,19530,9091,9200,2379 |
    Select-Object LocalAddress, LocalPort, OwningProcess
```

## 启停 Docker 基础设施

从项目根目录操作。Compose 项目名是 `salespulse`，七个容器共用 `SalesPulse-` 前缀。日常启动和检查可使用以下命令。

```powershell
docker compose config --quiet
docker compose up -d --wait --wait-timeout 180
docker compose ps
```

首次在其他机器上运行时，先准备好上表中的镜像。OpenSearch 使用本地 SmartCN 镜像，如果缺少该镜像，可以从根目录执行以下构建命令。构建需要访问插件下载源。

```powershell
docker build -f Deploy/docker/SmartCN.Dockerfile -t insurepulse-opensearch:3.10.1-smartcn Deploy/docker
```

若还没有根目录 `.env`，先用 PowerShell 执行 `./Deploy/config/New-LocalEnv.ps1`。脚本根据 [.env.example](../../.env.example) 生成独立随机密码，拒绝覆盖已有文件。OpenSearch 初始化密码必须符合镜像安装要求。已有数据卷完成服务端改密后，在本地 `.env` 设置 `OPENSEARCH_ADMIN_PASSWORD`，重建 OpenSearch 容器并重启 AI 和 Worker。容器复用原数据卷，健康检查和 Python 使用新密码。新建空卷时应先移除该覆盖值。Dashboards 后台仍使用独立的 `kibanaserver`。首次创建的数据库账户不会随模板变更自动重置。不要提交 `.env` 或分享展开后的 Compose 配置。

| 容器 | 本机访问与验证 | 数据位置 |
| --- | --- | --- |
| `SalesPulse-postgres` | `127.0.0.1:5432`，使用 `POSTGRES_DB`、`POSTGRES_USER` 和 `POSTGRES_PASSWORD` 连接业务库 | `salespulse_postgres` |
| `SalesPulse-redis` | `127.0.0.1:6379`，需 `REDIS_PASSWORD`，启用 AOF 每秒刷盘 | `salespulse_redis` |
| `SalesPulse-keycloak` | [管理控制台](http://127.0.0.1:8081/admin/)，首次使用 `KC_BOOTSTRAP_ADMIN_USERNAME` 和 `KC_BOOTSTRAP_ADMIN_PASSWORD` | PostgreSQL 的 `keycloak` 库 |
| `SalesPulse-etcd` | 仅在内部网络使用 `etcd:2379`，供 Milvus 保存元数据 | `salespulse_etcd` |
| `SalesPulse-minio` | [控制台](http://127.0.0.1:9001)，S3 API 使用 9000，使用 `MINIO_ROOT_USER` 和 `MINIO_ROOT_PASSWORD` | `salespulse_minio` |
| `SalesPulse-milvus` | `127.0.0.1:19530`，本地管理员为 `root`，密码为 `MILVUS_ROOT_PASSWORD`，可查看[就绪状态](http://127.0.0.1:9091/healthz) | `salespulse_milvus`、etcd 及 MinIO 的 `salespulse-milvus` 桶 |
| `SalesPulse-opensearch` | [HTTPS 集群状态](https://127.0.0.1:9200/_cluster/health)，账号 `admin`，改密后用 `OPENSEARCH_ADMIN_PASSWORD`，首次启动用 `OPENSEARCH_INITIAL_ADMIN_PASSWORD` | `salespulse_opensearch` |

### 本地 admin 连接测试

以下配置适用于已创建测试用户的开发环境。新建空数据卷时使用模板默认值。仅修改 `.env` 不会在 PostgreSQL、Milvus、Keycloak、etcd 或 OpenSearch 的已有数据卷上创建用户或修改密码。不要在共享或生产环境复用本机测试密码。

| 服务 | 本地 admin 的用途与配置 |
| --- | --- |
| PostgreSQL | 使用 `PG_TEST_ADMIN_PASSWORD` 连接 `insurepulse`，执行 `SELECT current_user, 1;`。Java 仍使用业务账号。 |
| Redis | 设置 `REDIS_ADMIN_STATE=on` 和 `REDIS_ADMIN_PASSWORD` 后重建 Redis 容器。以 `admin` 执行 `ACL WHOAMI` 和 `PING`，保留应用原有的默认账号。 |
| Keycloak | 在 `master` 域登录，管理账号对应 `KC_BOOTSTRAP_ADMIN_USERNAME` 和 `KC_BOOTSTRAP_ADMIN_PASSWORD`。 |
| MinIO | 控制台和 S3 API 使用 `MINIO_ROOT_USER`、`MINIO_ROOT_PASSWORD`。修改后同步重建 MinIO 和 Milvus。 |
| Milvus | 使用 `MILVUS_ADMIN_PASSWORD` 列出集合，保留系统账号 `root`。 |
| etcd | 内部网络使用 `ETCD_HEALTH_USER=admin` 和 `ETCD_ADMIN_PASSWORD`。可执行 `docker compose exec etcd etcdctl get /salespulse-test/probe -w json`。测试用户无权读取 Milvus 元数据。 |
| OpenSearch | 使用上表的当前管理密码。Dashboards 后台使用独立的服务账号。 |

etcd 开启认证前需预先创建系统用户、Milvus 用户和测试用户并分配权限，分别保存 `ETCD_ROOT_PASSWORD`、`ETCD_MILVUS_PASSWORD` 和 `ETCD_ADMIN_PASSWORD`。启用服务端认证后，将 `ETCD_AUTH_ENABLED` 设为 `true` 让 Milvus 使用自己的用户访问 `by-dev` 前缀。保留原有 etcd 数据卷与对应凭据。

### 日常操作

```powershell
docker compose logs --tail 80 milvus
docker compose exec redis redis-cli ping
docker compose exec etcd etcdctl endpoint health
docker compose stop
```

最后一条会停掉七项服务并保留数据。再次启动时使用上面的 `up` 命令。不要使用 `down -v`，该选项会删除项目数据卷。

### 初始化和依赖

- PostgreSQL 只在空数据卷上运行 [初始化脚本](../../Deploy/config/init-postgres.sh)，分别创建应用和 Keycloak 账户及数据库。管理账户 `postgres` 使用 `PG_ADMIN_PASSWORD`。Java 应使用业务账户。
- Keycloak 等待 PostgreSQL 就绪。当前启用开发模式，使用 `master` 管理入口。运行 `node Deploy/config/setup-keycloak.mjs` 初始化或核对独立的 `insurepulse` 业务域。详见 [W2 身份与登录验收](week-02.md)。
- Milvus 等待 etcd 和 MinIO 就绪。应用使用的文档桶应与 Milvus 内部存储分开。
- OpenSearch 使用单节点、本地演示证书和 SmartCN，浏览器会提示证书不受信任。当前镜像缺少可选性能分析组件的配套配置，启动时只在该容器中移除该插件。此配置仅用于本地开发。
- Vite 使用 `WEB_PORT`、`API_PORT`、`KEYCLOAK_PORT` 和 `KEYCLOAK_REALM` 设置本机地址和登录域。前端不读取后端凭据，模型服务的凭据不传入这七个容器。

## Java 后端

后端是 [Backend/Java/insurepulse-api](../../Backend/Java/insurepulse-api) 下的独立 Maven 工程，使用 JDK 17、Spring Boot 4.2.1 和 Maven Wrapper 3.9.16。API 运行在宿主机。启动需要 PostgreSQL 和 Redis。W3 上传与集成测试还需要 MinIO，见 [W3 部门知识库](week-03.md)。真实身份联调还需要 Keycloak，见 [W2 身份验收](week-02.md)。

### 在 PowerShell 中运行

从仓库根目录执行。首次运行会从 Maven Central 下载 Maven 和依赖。脚本自动寻找当前或相邻目录下的 JDK 17，也可以用 `-JdkHome` 指定位置。

```powershell
docker compose up -d --wait postgres redis minio
.\Backend\Java\insurepulse-api\dev.ps1 verify
.\Backend\Java\insurepulse-api\dev.ps1 run
```

- `verify` 在随机本机端口运行集成测试，再生成可执行 JAR。测试使用配置指向的本地开发库，会执行待应用的迁移。事务测试只在当前事务内设置标记。
- `run` 启动 API，按 Ctrl+C 停止。若 8080 已被占用，可以在当前终端指定另一个 `API_PORT`。
- `package` 跳过集成测试，可在 PostgreSQL 和 Redis 未运行时打包。产物位于工程的 `target/insurepulse-api-0.1.0-SNAPSHOT.jar`。
- 脚本只读取根目录 `.env` 中的 `POSTGRES_DB`、`POSTGRES_USER`、`POSTGRES_PASSWORD`、`REDIS_PASSWORD`、主机及端口变量，MinIO 连接、凭据和桶配置、`INGEST_WORKER_PASSWORD`、`CLAMD_PORT`，独立的建议服务凭据 `FEEDBACK_AI_PASSWORD`、[问答工具凭据](week-05.md#day-2-内部问答工具) `QA_TOOL_PASSWORD`，以及 `KEYCLOAK_REALM`、`OIDC_ISSUER_URI` 和 `OIDC_AUDIENCE`。已设置的进程环境变量优先。请勿用生产凭据运行本地脚本。

在 IntelliJ IDEA 中打开 [pom.xml](../../Backend/Java/insurepulse-api/pom.xml)，选用 JDK 17 和 Maven Wrapper，运行 `com.insurepulse.InsurePulseApplication`。直接使用 IDE 或 JAR 启动时需自行提供上述环境变量。直接调用 Maven 时，将 `INSUREPULSE_INTEGRATION_TESTS` 设为 `true` 才会启用集成测试。

### 启动验收

| 本地地址 | 用途 |
| --- | --- |
| [整体健康状态](http://127.0.0.1:8080/actuator/health) | 汇总应用和依赖的健康状态 |
| [存活检查](http://127.0.0.1:8080/actuator/health/liveness) | 判断应用进程是否存活 |
| [就绪检查](http://127.0.0.1:8080/actuator/health/readiness) | 检查应用、PostgreSQL 和 Redis 是否可用 |
| [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html) | 查看本地 API 文档 |
| [OpenAPI JSON](http://127.0.0.1:8080/v3/api-docs) | 前端联调用的接口描述 |

正常时三个健康端点均返回 HTTP 200 和 `UP`。只公开 Actuator 的健康端点，响应隐藏组件详情。`GET /api/v1/auth/identity` 要求提供 Keycloak 访问令牌。匿名请求应返回 HTTP 401。

### 数据库约定

Flyway 在业务库中管理 `insurepulse` schema 和 `flyway_schema_history`。首次迁移限定 schema 访问权限，不创建业务表。后续迁移放在 [db/migration](../../Backend/Java/insurepulse-api/src/main/resources/db/migration)，[V2](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V2__organization_and_accounts.sql) 已创建组织与账户模型，使用 PostgreSQL 的 `btree_gist` 扩展约束有效期。[V3](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V3__record_access.sql) 强制执行示例记录的行级安全策略。[V4](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V4__department_documents.sql) 增加部门库、文档 ACL、不可变版本与隔离任务。[V5](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V5__document_ingest_leases.sql) 增加扫描和解析租约。[V6](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V6__document_vectors.sql) 增加向量任务和分块表，后续迁移从 V7 递增，保留已执行脚本。演示账户和记录通过 [W2 本地初始化](week-02.md) 写入。Keycloak 使用独立数据库。

[Spring Boot 4.2 的 jOOQ 集成](https://docs.spring.io/spring-boot/reference/data/sql.html#data.sql.jooq) 要求 Java 21。为保留 JDK 17，项目使用 jOOQ 3.19.40，通过 `TransactionAwareDataSourceProxy` 与 Spring JDBC 共享事务。业务代码注入 `DSLContext`，在服务层使用 Spring 的 `@Transactional`。

## Python AI 与 Worker

两个应用使用 Python 3.12，各自维护 `.venv`、`pyproject.toml` 和 `uv.lock`，通过相对路径引用同一个 [insurepulse-search](../../Backend/Python/insurepulse-search) 包。这个包提供配置、检索客户端、BGE-M3 编码和候选检索，无需单独启动。开发时保留三个目录的相对位置。

### 首次准备

在仓库根目录使用 PowerShell。先按上面的 Docker 说明准备根目录 `.env` 和镜像。本机已有凭据时保留原文件。uv 使用已安装的 Python 3.12。

```powershell
docker compose up -d --wait --wait-timeout 180 milvus opensearch
.\Backend\Python\dev.ps1 sync
.\Backend\Python\dev.ps1 verify
```

`sync` 按各自的锁文件安装依赖，并从 `SalesPulse-opensearch` 读取公开的 CA 证书到 `.local/opensearch-ca.pem`。证书没有加入系统信任库。如果重建容器后证书发生变化，重新执行 `sync`。设置 `OPENSEARCH_CA_FILE` 为已有 CA 文件的绝对路径时，脚本会跳过导出。

### 启动与验收

在两个终端中分别执行下列命令，按 Ctrl+C 停止对应进程。

| 目标 | 在仓库根目录执行 |
| --- | --- |
| FastAPI | `.\Backend\Python\dev.ps1 ai` |
| FastAPI 含 [W5 混合检索](week-05.md#day-3-混合检索与证据复核)，与上一项二选一 | `.\Backend\Python\dev.ps1 qa` |
| 常驻 Worker | `.\Backend\Python\dev.ps1 worker` |

- [W5 问答与 SSE](week-05.md#day-4-带引用的回答与-sse) 使用 `qa` 启动。`QA_PROVIDER` 默认 `sources`。仅在允许发送问题和授权摘录的环境设置 `QA_PROVIDER=model`，并配置 `LLM_BASE_URL`、`LLM_MODEL` 和 `LLM_API_KEY`。修改后重启 Python 服务。
- [存活检查](http://127.0.0.1:8000/health/liveness) 只验证 HTTP 服务能否响应。
- [就绪检查](http://127.0.0.1:8000/health/readiness) 使用 PyMilvus 列出集合，使用 opensearch-py 检查集群状态和 SmartCN 中文分词。空集合允许通过。两个依赖均可用时返回 HTTP 200 和 `{"status":"UP","milvus":true,"opensearch":true}`，否则返回 HTTP 503 和各自的可用状态。
- [Swagger UI](http://127.0.0.1:8000/docs) 和 [OpenAPI JSON](http://127.0.0.1:8000/openapi.json) 描述当前健康检查接口。AI 只绑定本机，业务请求后续通过 Java API 进入。
- Worker 不监听 HTTP 端口。启动后立即检查依赖，正常时每 30 秒检查一次，故障时每 5 秒重试。同时从本机 Java 领取已通过扫描的文档，解析后回报。需准备 `INGEST_WORKER_PASSWORD` 和本机 ClamAV，详见 [W3 Day 2](week-03.md#day-2-扫描任务领取与解析)。单次轮询使用 `./Backend/Python/dev.ps1 ingest-once`。向量任务另用 `./Backend/Python/dev.ps1 vectors`，模型准备和语义检索验收见 [W3 Day 3](week-03.md#day-3-分块bge-m3-与-milvus)。
- `./Backend/Python/dev.ps1 search` 处理全文索引、双侧核对和失效版本清理。单次领取用 `search-once`。依赖 Java API、Milvus 与启用 SmartCN 的 OpenSearch。发布和撤回测试见 [W3 Day 4](week-03.md#day-4-双索引与发布)。

| 验证命令 | 范围 |
| --- | --- |
| `.\Backend\Python\dev.ps1 test` | 运行两个应用及共享包的 pytest 测试，无需运行 Docker |
| `.\Backend\Python\dev.ps1 check` | 运行一次 Worker 真实检查。正常时退出码为 0，任一服务不可用时失败 |
| `.\Backend\Python\dev.ps1 verify` | 先执行测试，再执行一次真实检查 |

### 配置与 PyCharm

配置以进程环境变量为先，其次使用根目录 `.env`。默认端口对应 `AI_PORT=8000`、`MILVUS_PORT=19530` 和 `OPENSEARCH_PORT=9200`。本地开发复用 Day 2 的 `MILVUS_ROOT_PASSWORD` 和 `OPENSEARCH_ADMIN_PASSWORD`，分别对应 `root`、`admin`。未设置后者时使用 `OPENSEARCH_INITIAL_ADMIN_PASSWORD`。这些凭据权限较高，仅用于本机开发。连接 OpenSearch 时验证 CA 和主机名。不要把 `.env`、证书或虚拟环境提交到 Git。

在 PyCharm 中分别选择下面的现有解释器。以仓库为起点，运行模块时选择对应的应用目录作为工作目录。

| 应用 | Windows 解释器路径 | Python 模块 |
| --- | --- | --- |
| AI | `Backend\Python\insurepulse-ai\.venv\Scripts\python.exe` | `insurepulse_ai` |
| Worker | `Backend\Python\insurepulse-worker\.venv\Scripts\python.exe` | `insurepulse_worker` |

## React 前端与三端联调

[insurepulse-web](../../Frontend/insurepulse-web) 使用 React 19、TypeScript 5、Vite、Ant Design 5、React Router 和 TanStack Query。登录后的默认首页为 [W5 问保脉](week-05.md)（`/ask`）。工作台（`/workspace`）接入 Keycloak 登录，显示业务账户和授权范围内的示例记录，见 [W2 验收说明](week-02.md)。页面 `/feedback` 支持保存和编辑私人跟进草稿，升级演示数据及四账号验收见 [W4 Day 1](week-04.md)。使用「生成建议」时需要 Python AI，默认在本机按规则提取，模型配置留空，详见 [W4 Day 2](week-04.md#day-2-跟进建议)。页面 `/knowledge` 管理文档和当前版本。启动 Vite 后执行 `pnpm --dir Frontend/insurepulse-web smoke:library`，所需进程和合成数据说明见 [W3 Day 5](week-03.md#day-5-知识库页面与原件下载)。使用本机的 Node.js 26.15.1、pnpm 12.30.1 和仓库中的锁文件。

### 本地启动

在仓库根目录打开 PowerShell，首次安装依赖或拉取锁文件变更后执行以下准备命令。全新环境需要先按照上文生成本地凭据、准备 SmartCN 镜像。

```powershell
docker compose up -d --wait --wait-timeout 180
.\Backend\Python\dev.ps1 sync
pnpm --dir Frontend/insurepulse-web install --frozen-lockfile
```

然后分别在三个终端中执行下表命令。每个进程都在前台运行，按 Ctrl+C 可单独停止。Worker 无需参与三端检查。

| 终端 | 命令 | 验收地址 |
| --- | --- | --- |
| Python AI | `.\Backend\Python\dev.ps1 ai` | [AI 就绪](http://127.0.0.1:8000/health/readiness) |
| Java API | `.\Backend\Java\insurepulse-api\dev.ps1 run` | [聚合检查](http://127.0.0.1:8080/api/v1/system/health) |
| React | `pnpm --dir Frontend/insurepulse-web dev` | [工作台](http://127.0.0.1:5173/) · [运行概览](http://127.0.0.1:5173/monitor) |

运行概览默认在前台每 30 秒刷新，可以暂停或手动检查。点击服务卡片可查看检查范围和路径。[检查记录](http://127.0.0.1:5173/history) 只保留当前页面的最近 60 次结果，重新加载后清空。使用默认端口时，在第四个终端执行 `pnpm --dir Frontend/insurepulse-web smoke`，可用本机 Chrome 验证真实连接、刷新、详情、历史页、异常展示和不同屏幕宽度。调整前端端口后要同步给测试进程设置 `WEB_PORT`。

### 健康检查与 API 契约

- 浏览器请求同源的 `/health.json` 和 `/api/v1/system/health`。Vite 开发及预览服务器仅将 `/api/` 转发给本机 Java。后续静态部署也需要提供这个代理和 SPA 路由回退。
- Java 读取 Actuator 的 readiness 结果，再请求 Python 的 `/health/readiness`。仅返回 `api` 和 `ai` 各自的 `status`、`latencyMs`。各项耗时对应不同的检查步骤，不代表端到端业务耗时。
- `UP` 表示已就绪，`DOWN` 表示服务返回了异常结果，`UNREACHABLE` 表示无法连接。两个后端都正常时响应 HTTP 200，否则响应 HTTP 503 并保留分项结果。若浏览器无法获取 Java 报告，AI 显示“待确认”。
- 公开业务接口统一采用 `/api/v1/` 前缀，路径用小写连字符，JSON 字段用 camelCase。接口变更后先运行 Java 集成测试导出 `target/openapi.json`，再生成 [OpenAPI 快照](../../Frontend/insurepulse-web/openapi.json) 和 [TypeScript 类型](../../Frontend/insurepulse-web/src/api.d.ts)。两份生成文件一起纳入版本管理。

```powershell
.\Backend\Java\insurepulse-api\dev.ps1 verify
pnpm --dir Frontend/insurepulse-web api:generate
pnpm --dir Frontend/insurepulse-web api:check --from-java
pnpm --dir Frontend/insurepulse-web verify
```

只验证已有前端契约、Vitest、类型和生产构建时，执行最后一条即可。构建产物位于 `Frontend/insurepulse-web/dist`。

### GitHub Actions

[CI 工作流](../../.github/workflows/ci.yml) 配置了向 `main` 推送、向 `main` 提交拉取请求和手动触发。为了避免把本地凭据传到 CI，Java 任务在临时运行器上单独生成开发凭据。

| 任务 | 覆盖范围 |
| --- | --- |
| Compose, Java and React | 校验 Compose，启动 PostgreSQL、Redis 和 MinIO，运行 Maven 集成测试，校验 Java 与前端契约一致，执行 Vitest、TypeScript 检查及生产构建 |
| Python AI and Worker | 按两份 uv 锁文件安装依赖，运行不依赖在线服务的 pytest、Ruff 代码和格式检查 |

真实 Milvus、SmartCN 和 Chrome 联调保留为本地验收项。可通过 `.\Backend\Python\dev.ps1 verify` 和前述 `smoke` 命令复查。
