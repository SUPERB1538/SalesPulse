# 本地开发环境

## 工具与版本

以下为 2026-12-24 在 Windows 上核对的结果。应用依赖是建项时的选型。

| 用途 | 本机已验证 | 工程约定 |
| --- | --- | --- |
| 版本控制 | Git 2.50.1.windows.1 | UTF-8，默认 LF，Windows 脚本 CRLF |
| Java | Temurin 17.0.21.1，Maven 3.10.3 | Day 3 采用 Spring Boot 4.2.x、JDK 17 和 Maven Wrapper 3.9.x |
| Python | CPython 3.12.16，uv 0.14.0 | Day 4 用 uv 为 AI 和 Worker 分别管理依赖，提交各自的 uv.lock |
| 前端 | Node.js 26.15.1，pnpm 12.30.1 | 沿用本机版本。Day 5 采用 React 19、TypeScript 5、Ant Design 5 和 Vite，提交 pnpm-lock.yaml |
| 容器 | Docker CLI 29.10.2，Compose v5.8.1 | 使用 Linux 容器，Compose 项目名为 insurepulse |

Spring Boot 按 [4.2 系列系统要求](https://docs.spring.io/spring-boot/4.2/system-requirements.html) 选择，兼容项目的 JDK 17 和 Maven 3.9.x。Day 3 建项时锁定补丁版本并验证依赖。

### PowerShell 复查

在当前终端指定已安装的 JDK 17 根目录，关闭终端后恢复原设置。IDE 的项目 SDK 和 Maven 运行时也应选用同一 JDK。

```powershell
$env:JAVA_HOME = Read-Host '输入 JDK 17 根目录（不含 bin）'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
java -version
javac -version
mvn.cmd -version
```

三条命令的 Java 主版本均应为 17。Python 解释器由 uv 管理，可独立于系统默认 Python 定位。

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

计划在宿主机使用 `127.0.0.1`。前端地址为 `http://127.0.0.1:5173`，业务 API 地址为 `http://127.0.0.1:8080`。容器互访使用 Compose 服务名和容器端口。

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

Day 1 检查时，上述端口均无 TCP 监听。启动服务前可再次检查占用情况。

```powershell
Get-NetTCPConnection -State Listen |
    Where-Object LocalPort -in 5173,8080,8000,5432,6379,8081,9000,9001,19530,9091,9200,2379 |
    Select-Object LocalAddress, LocalPort, OwningProcess
```

## 配置管理

以仓库根目录的 [.env.example](../../.env.example) 为准。Day 2 配置 Compose 时，若本地尚无 `.env`，可复制模板并在本地填写所需凭据。模板不能直接用于启动服务。

- `COMPOSE_PROJECT_NAME` 和 `BIND_HOST` 控制项目名及绑定地址。更改 `API_PORT` 时同步更新 `VITE_API_BASE_URL`。所有 `VITE_` 变量都应视为公开内容。
- `POSTGRES_DB`、`POSTGRES_USER`、`REDIS_KEY_PREFIX` 和 `KEYCLOAK_REALM` 约定本地命名。数据库、缓存、对象存储、身份服务及搜索服务分别使用独立凭据。
- `LLM_BASE_URL` 和 `LLM_API_KEY` 只提供给 AI 服务。真实密钥、含客户信息的原件和导出文件均不得提交。
