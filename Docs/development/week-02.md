# W2 身份与权限

开发依据为「开发计划」中含 Redis 的 14 周单人 MVP 时间表和产品设计 V2.0 第 9、11 章。W1 已确定使用 Keycloak 26.0.0、本机 Node.js 和 pnpm，以及现有的 Java 17 工程。原计划按周验收，下表是本周的执行顺序。

| 日期 | 任务 | 验收 |
| --- | --- | --- |
| Day 1 · 已完成 | Keycloak 业务域、OIDC 客户端、四个测试身份 | Chrome 完成授权码和 PKCE S256 登录、验签、退出，拒绝不合规请求 |
| Day 2 · 已完成 | Spring Security 资源服务器 | 校验签名、签发者、受众和有效期，覆盖缺失、过期和错误受众令牌，保留健康检查 |
| Day 3 · 已完成 | PostgreSQL 组织、部门、团队、账户、管理关系及角色 | Flyway 迁移、外键、复合唯一及检查约束，按签发者和主体关联四个身份，分开建模角色与数据范围 |
| Day 4 | A0/A1、对象 ACL、RLS 和权限缓存设计 | 请求按事务设置身份，无身份默认拒绝，直接查询和 API 均不可越权。明确 Redis 权限键、版本、过期与失效机制 |
| Day 5 | React 主界面、登录、退出和当前账户范围 | 四个账号逐一验收，验证两名销售互不可见、主管仅看直属团队、系统管理员默认无客户明细 |

## Day 1 复现

从仓库根目录执行。使用已有的本地 `.env` 和 Chrome。新环境先按[开发环境](environment.md)生成凭据。只需 PostgreSQL 和 Keycloak 两个容器。测试会临时监听 Web 端口，先确保该端口空闲。

```powershell
docker compose up -d --wait --wait-timeout 180 postgres keycloak
node Deploy/config/setup-keycloak.mjs
pnpm --dir Frontend/insurepulse-web install --frozen-lockfile
pnpm --dir Frontend/insurepulse-web smoke:oidc
```

[初始化脚本](../../Deploy/config/setup-keycloak.mjs)仅连接本机。它使用根目录 `.env` 中的 `KC_BOOTSTRAP_ADMIN_USERNAME` 和 `KC_BOOTSTRAP_ADMIN_PASSWORD` 登录 `master` 的管理接口，完成后退出。业务域不存在时一次性创建。已有域只做核对，不重设密码、不覆盖已有配置。

四个随机密码保存在本机 `.local/keycloak-users.json`，已被 Git 忽略。文件仅供本地测试，不能提交、共享或放到前端。若文件遗失但数据卷仍在，需要恢复原文件，或在[管理控制台](http://127.0.0.1:8081/admin/)的 `insurepulse` 域重置相应测试密码并同步本地文件。保留现有数据卷。

| 账号 | 测试身份 | 后续业务授权预期 |
| --- | --- | --- |
| `sales-a` | 销售 A | A0 本人，不能查看 B 的客户 |
| `sales-b` | 销售 B | A0 本人，不能查看 A 的客户 |
| `lead-c` | 主管 C | A1 本人及直属团队，管理关系以业务库为准 |
| `admin-d` | 系统管理员 D | 默认无客户明细，无 Keycloak 管理权限 |

当前四个账号仅用于身份验证。Java 后续用 `(iss, sub)` 关联业务账户，依据 PostgreSQL 的有效管理关系、角色、范围和 ACL 判定权限。不得使用用户名、显示名称、前端参数或 Redis 缓存单独授权。新建业务域会生成新的主体 ID。

## OIDC 接口约定

| 项目 | 本机默认值 |
| --- | --- |
| 签发者 | `http://127.0.0.1:8081/realms/insurepulse` · [发现文档](http://127.0.0.1:8081/realms/insurepulse/.well-known/openid-configuration) |
| Web 客户端 | `insurepulse-web`，公共客户端，无客户端密钥，只用授权码和 PKCE S256 |
| Web 来源 | `http://127.0.0.1:5173` |
| 登录回调 | `http://127.0.0.1:5173/auth/callback` |
| 退出回调 | `http://127.0.0.1:5173/` |
| API 客户端 | `insurepulse-api`，仅接收 Bearer 访问令牌，不提供浏览器登录 |
| 令牌受众 | 访问令牌为 `insurepulse-api`，ID 令牌为 `insurepulse-web` |

使用 `127.0.0.1`，保持协议、域名、端口和路径一致。默认端口取自根目录 `.env` 中的 `KEYCLOAK_PORT` 和 `WEB_PORT`。已有域修改 Web 端口后，需在控制台同步来源和两条回调地址，再重新检查。这里的 HTTP、开发模式和本地测试账号只适用于本机。

[浏览器验收脚本](../../Frontend/insurepulse-web/scripts/oidc-smoke.mjs)用临时空白页接收回调，真实访问 Keycloak 并在 Chrome 内交换授权码，检查 `state`、`nonce`、签名、签发者、受众、有效期和四个不同主体。退出后静默登录应返回 `login_required`。缺少 PKCE、使用 `plain` 或使用未登记的回调地址都应被拒绝。此项验收不覆盖 React 登录页面、Java 鉴权或数据隔离，Java 鉴权见下文。

## Day 2 复现

在仓库根目录执行以下命令。先按 Day 1 准备本地测试账号和前端依赖。Java 集成测试使用临时 RSA 密钥和本机公钥端点，通过 HTTP 请求验证实际的 Spring Security 过滤器，独立于 Keycloak 中的测试数据。

```powershell
docker compose up -d --wait --wait-timeout 180 postgres redis keycloak
.\Backend\Java\insurepulse-api\dev.ps1 verify
pnpm --dir Frontend/insurepulse-web api:check --from-java
pnpm --dir Frontend/insurepulse-web verify
.\Backend\Java\insurepulse-api\dev.ps1 run
```

保持 Java API 运行，在另一个终端从仓库根目录执行以下命令。请留出 Web 端口供临时回调页使用。

```powershell
pnpm --dir Frontend/insurepulse-web smoke:identity
```

该命令用 Chrome 逐个登录四个账号。脚本将访问令牌送到本机 Java API，核对 `issuer` 和 `subject`，同时验证缺少令牌或使用 Web ID 令牌会返回 401。每个账号检查完毕后退出。用 Ctrl+C 停止前一个终端中的 Java API。

### 身份接口

`GET /api/v1/auth/identity` 通过 `Authorization: Bearer <access_token>` 接收访问令牌。响应只包含已验证的签发者和主体标识，不建立登录会话。Day 3 使用这两个字段关联业务账户。

| 请求条件 | 预期结果 |
| --- | --- |
| Keycloak 签发、受众包含 `insurepulse-api`、在有效期内且主体非空的 Bearer 访问令牌 | 200，返回 `issuer` 和 `subject`，禁止缓存 |
| 无令牌、格式错误、签名无效、签发者或受众不符、令牌类型错误、主体为空 | 401，携带 Bearer 认证提示 |
| 缺少过期时间、已过期或尚未生效 | 401，按服务器时间检查，未设置时钟宽限期 |
| 持有效令牌访问未开放的路径 | 403，默认拒绝 |

Java 根据 `KEYCLOAK_PORT` 和 `KEYCLOAK_REALM` 生成默认签发者地址，按需从该地址下的 `/protocol/openid-connect/certs` 获取公钥。可用 `OIDC_ISSUER_URI` 和 `OIDC_AUDIENCE` 覆盖 Java 配置。本机联调复用 Day 1 的默认配置。

既有健康检查和本地 Swagger 文档可匿名读取。当前接口仅验证登录身份。业务账户与范围通过下方接口读取。

## Day 3 业务账户

### 初始化与复测

在仓库根目录执行。使用 Day 1 的本地 `.env`、前端依赖和 Chrome。首次准备演示数据时使用以下命令。

```powershell
docker compose up -d --wait --wait-timeout 180 postgres redis keycloak
.\Backend\Java\insurepulse-api\dev.ps1 verify
.\Backend\Java\insurepulse-api\dev.ps1 run -SeedAccounts
```

`-SeedAccounts` 调用本机 Keycloak 管理脚本，核对四个测试账号并取得实际用户 ID。Java 在 `local-seed` 配置下将机构、部门、团队、账户、角色及授权写入同一事务。初始化限本机 `insurepulse` 库和业务域。已有演示机构时只核对主体绑定，保留现有角色、状态及范围。若重建业务域后 ID 变化，先核对新旧绑定，脚本会拒绝自动改绑。

保持 Java 运行，另开终端并留出 Web 端口。以下命令检查四个账号的登录、退出、身份接口、业务账户、管理关系和数据范围。

```powershell
pnpm --dir Frontend/insurepulse-web smoke:accounts
```

之后可用普通 `dev.ps1 run` 启动。普通启动和 Flyway 迁移均不创建演示账户。已有的 `smoke:identity` 仍可单独验证 Day 2。

### 模型与接口

[V2 迁移](../../Backend/Java/insurepulse-api/src/main/resources/db/migration/V2__organization_and_accounts.sql) 使用机构作为租户边界，当前一个身份只对应一个业务账户。

| 表 | 用途 |
| --- | --- |
| `organization`、`department`、`team` | 机构、部门与团队，复合外键保证上下级归属同一租户 |
| `account` | 全局唯一的 `(issuer, subject)` 绑定、显示名和启用状态 |
| `team_membership` | 保存团队归属、直属主管和有效期。主管必须属于同一团队，账户不能管理自己 |
| `role_template`、`role_action`、`account_role` | 角色、动作集合及有时效的角色分配 |
| `scope_grant` | 独立的数据范围授权，MVP 支持 A0、A1。管理员 D 无范围记录 |

时间区间包含起点、排除终点。调组时结束原归属并新增归属。角色与范围绑定归属记录，旧授权不会自动转入新团队。数据库拒绝同一账户时间重叠的归属、同一归属时间重叠的范围，以及同时重复分配相同角色。

`GET /api/v1/auth/me` 使用 Day 2 的 Bearer 访问令牌。服务端从已验证的 `iss` 和 `sub` 查询当前有效归属。无效令牌返回 401，未绑定、停用或无有效团队归属返回 403。成功返回 200，并设置 `Cache-Control: no-store`。没有有效主管时省略 `managerAccountId`，没有授权范围时省略 `scopeCode`。客户端不能指定其他账户。

Day 3 验收覆盖账户映射和权限配置。客户数据查询的 A0/A1 执行、ACL、RLS 和权限缓存设计留在 Day 4。
