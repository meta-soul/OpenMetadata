# OpenMetadata OIDC 集成指南 — auto / manual 模式与 Helm 配置

> 面向 `lakeinsight-helm` 集成 agent。涵盖 Custom OIDC `auto` 与 `manual` 两种发现模式的参数、注意事项、Helm 配置方式、生产推荐配置、排障，以及 **MCP Server（fix14+，基于 `/openmetadata` basePath）** 的配置。

## 1. 背景与适用范围

OpenMetadata（本仓库 fork，基线 `1.12.9`）扩展了 Custom OIDC，新增 `discoveryMode: auto | manual`：

- **auto**：标准 OIDC，通过 `/.well-known/openid-configuration` 发现端点，id_token 为 JWT，由 IdP JWKS 验签。
- **manual**：面向无 discovery 文档、返回不透明 token / 无 id_token / 仅靠 userinfo 端点提供用户身份的 IdP（如 chagee SSO / Casdoor 风格）。manual 模式下 OpenMetadata **始终自签 RS256 JWT** 供浏览器和 API 使用，`publicKeyUrls` 强制指向 OM 自身 JWKS。

本指南适用于：
- chagee 生产环境（`https://lakehouse.chagee.com/openmetadata`，对接 `https://sso.chagee.com`）
- lakeinsight staging（Casdoor，`https://lakeinsight-staging.dmetasoul.com/openmetadata`）
- 任何采用 lakeinsight `AuthOauth(type=1)` 风格的 IdP

## 2. 配置存储：双轨制（关键概念）

OpenMetadata 鉴权配置有**两个来源**，理解这一点是 Helm 集成的基础：

| 来源 | 位置 | 作用 | 是否支持 manual 字段 |
|------|------|------|----------------------|
| Bootstrap YAML | `conf/openmetadata.yaml` → 环境变量 | 首次启动初始化 | **否**（仅 auto 字段有 env 占位符） |
| 运行时 DB 配置 | `openmetadata_settings` 表，`configtype='authenticationConfiguration'` | 首次保存后**优先于** YAML | **是**（完整支持 auto + manual） |

**结论**：`conf/openmetadata.yaml` 当前**未**为 manual 模式字段（`discoveryMode`、`authorizationEndpoint`、`userInfoEndpoint`、`userInfoTokenHeaderType`、`userInfoFieldMapping`、`displayNameClaim` 等）提供环境变量占位符。因此 Helm 集成 manual 模式有三种可行路径（见第 5 节）。

## 3. auto 模式参数清单

### 3.1 `authenticationConfiguration`（顶层）

| 字段 | 环境变量 | 必填 | 说明 |
|------|----------|------|------|
| `provider` | `AUTHENTICATION_PROVIDER` | 是 | 设为 `custom-oidc` |
| `clientType` | `AUTHENTICATION_CLIENT_TYPE` | 是 | `confidential`（SSO 场景） |
| `providerName` | `CUSTOM_OIDC_AUTHENTICATION_PROVIDER_NAME` | 是 | 登录页按钮文案，如 `chagee-sso` |
| `authority` | `AUTHENTICATION_AUTHORITY` | 是 | IdP issuer 基址 |
| `clientId` | `AUTHENTICATION_CLIENT_ID` | 是 | 顶层 client id |
| `callbackUrl` | `AUTHENTICATION_CALLBACK_URL` | 是 | `{对外域名}/callback` |
| `publicKeyUrls` | `AUTHENTICATION_PUBLIC_KEYS` | 是 | IdP JWKS URL 列表 |
| `tokenValidationAlgorithm` | `AUTHENTICATION_TOKEN_VALIDATION_ALGORITHM` | 否 | 默认 `RS256` |
| `jwtPrincipalClaims` | `AUTHENTICATION_JWT_PRINCIPAL_CLAIMS` | 是 | claim 顺序数组 |
| `jwtPrincipalClaimsMapping` | `AUTHENTICATION_JWT_PRINCIPAL_CLAIMS_MAPPING` | 否 | `username:xxx,email:yyy` |
| `enableSelfSignup` | `AUTHENTICATION_ENABLE_SELF_SIGNUP` | 否 | 默认 `true` |
| `enableAutoRedirect` | `AUTHENTICATION_ENABLE_AUTO_REDIRECT` | 否 | 默认 `false`，**生产建议 false** |
| `forceSecureSessionCookie` | `FORCE_SECURE_SESSION_COOKIE` | 否 | 反代终止 SSL 时设 `true` |

### 3.2 `oidcConfiguration`（auto 模式）

| 字段 | 环境变量 | 必填 | 说明 |
|------|----------|------|------|
| `id` | `OIDC_CLIENT_ID` | 是 | OIDC client id |
| `secret` | `OIDC_CLIENT_SECRET` | 是 | OIDC client secret |
| `type` | `OIDC_TYPE` | 否 | `google`/`azure`/`okta`/`auth0`/空 |
| `scope` | `OIDC_SCOPE` | 否 | 默认 `openid email profile` |
| `discoveryUri` | `OIDC_DISCOVERY_URI` | **是** | `/.well-known/openid-configuration` |
| `disablePkce` | `OIDC_DISABLE_PKCE` | 否 | 默认 `true` |
| `clientAuthenticationMethod` | `OIDC_CLIENT_AUTH_METHOD` | 否 | 默认 `client_secret_post` |
| `callbackUrl` | `OIDC_CALLBACK` | 是 | `{对外域名}/callback` |
| `serverUrl` | `OIDC_SERVER_URL` | 是 | `{对外域名}` |
| `tenant` | `OIDC_TENANT` | 否 | Azure 用 |
| `sessionExpiry` | `OIDC_SESSION_EXPIRY` | 否 | 默认 `604800` |

### 3.3 auto 模式注意事项

1. **`publicKeyUrls` 必须指向 IdP JWKS**，因为 JwtFilter 直接验签 IdP 的 id_token。
2. **`jwtPrincipalClaims` 顺序决定用户名提取**：第一个匹配到的 claim 被用作 `User.name`。若 IdP 的 `sub` 是 UUID 而 `name`/`preferred_username` 才是真实用户名，务必把 `email`/`name`/`preferred_username` 排在 `sub` 之前。
3. **`User.name` 必须等于 claim 值**，否则 `loggedInUser` 返回 404 并触发"Join Organization"流程。Casdoor staging 实测可用顺序：`["email","name","displayName","preferred_username","username","sub"]`（`name` claim 含真实用户名 `001`）。
4. **`enableAutoRedirect` 生产建议 false**，否则访问登录页直接跳 IdP，排障困难。若误开，用 SQL 关闭：
   ```sql
   UPDATE openmetadata_settings
   SET json = jsonb_set(json, '{enableAutoRedirect}', 'false'::jsonb, true)
   WHERE configtype = 'authenticationConfiguration';
   ```
5. **id_token 算法**：若 IdP 用 ES256，需将 `tokenValidationAlgorithm` 设为 `ES256`，并确保 `publicKeyUrls` 指向 ES256 JWKS。

## 4. manual 模式参数清单

manual 模式字段**未在 `conf/openmetadata.yaml` 暴露环境变量**，需通过 API 或 DB 配置（见第 5 节）。以下为完整字段。

### 4.1 `oidcConfiguration`（manual 模式新增字段）

| 字段 | 必填 | 默认 | 说明 |
|------|------|------|------|
| `discoveryMode` | 是 | `auto` | 设为 `manual` |
| `issuer` | 否 | — | IdP issuer 标识，用于构造 `OIDCProviderMetadata` |
| `authorizationEndpoint` | **是** | — | OAuth2 授权端点 |
| `tokenEndpoint` | **是** | — | OAuth2 token 端点 |
| `userInfoEndpoint` | **是** | — | OIDC userinfo 端点，OM 用 access_token 调用获取用户属性 |
| `logoutEndpoint` | 否 | — | end-session 端点 |
| `jwksUri` | 否 | — | **最终设计不用于填充 publicKeyUrls**；留空即可 |
| `userInfoTokenHeaderType` | 否 | `bearer` | `raw` = `Authorization: <token>`（无 Bearer 前缀）；`bearer` = `Authorization: Bearer <token>` |
| `scope` | 否 | `openid email profile` | **多数 lakeinsight 风格 IdP 需设为空字符串 `""`**（拒绝 `openid`） |
| `disablePkce` | 否 | `true` | lakeinsight 风格 IdP 通常需 `true` |
| `clientAuthenticationMethod` | 否 | `client_secret_post` | 多数需 `client_secret_post` |
| `id` / `secret` | 是 | — | client 凭据 |
| `callbackUrl` | 是 | — | `{对外域名}/callback` |
| `serverUrl` | 是 | — | `{对外域名}`（用于构造 OM JWKS URL） |

### 4.2 `authenticationConfiguration`（manual 模式新增字段）

**`userInfoFieldMapping`**（对齐 lakeinsight `name_field`/`display_name_field`/`uid_field`）：

| 字段 | lakeinsight 对应 | 用途 |
|------|------------------|------|
| `userNameField` | `name_field` | → `User.name` 查找键（预同步用户匹配） |
| `emailField` | （OM 专有） | → `User.email`，默认 `email` |
| `displayNameField` | `display_name_field` | → `User.displayName` 回填（DB 为空时） |
| `userIdField` | `uid_field` | 仅参考/日志，OM User 无 uid 列 |

**`displayNameClaim`**（仅 auto 模式）：id_token 中 display name 的 claim 名（如 `nickname`）。manual 模式用 `userInfoFieldMapping.displayNameField` 代替。

### 4.3 manual 模式核心行为

1. **始终自签 OM RS256 JWT**：callback 与 refresh 路径都会用 userinfo 结果构造 claims，调用 `JWTTokenGenerator` 生成 `tokenType=OM_USER` 的 JWT，替换 `credentials.idToken`。即使 IdP 返回 id_token 也忽略。
2. **`publicKeyUrls` 强制指向 OM JWKS**：保存 SSO 配置时，`SystemRepository.autoPopulatePublicKeyUrlsIfNeeded` 在 manual 模式下将 `publicKeyUrls` 设为 `{serverUrl}/api/v1/system/config/jwks`，确保 JwtFilter 能验签 OM 自签 JWT。
3. **空 scope 支持**：`scope` 为空时，`toAuthorizationQueryString` 手动拼接 URL，不传 `scope` 参数，避免 Nimbus 强制注入 `openid`。
4. **预同步用户查找**：`getOrCreateOidcUser` 用 `userNameField` 提取的值查找已存在的 `User.name`，找到则更新（回填空 `displayName`），找不到才创建。避免 `User.name ≠ email 前缀` 时的 `duplicate key value violates unique constraint "user_entity_email_key"` 错误。
5. **redirect 用户名提取**：`sendRedirectWithToken` 检测到 OM 自签 JWT（含 `tokenType`）时，直接从 `sub`/`username`/`preferred_username` 取用户名，**不**走 `jwtPrincipalClaims` 顺序（避免从 email 前缀误提取）。

### 4.4 manual 模式注意事项

1. **`scope` 留空**：chagee SSO 等会拒绝 `openid` scope，必须设 `scope: ""`。
2. **`disablePkce: true`**：lakeinsight 风格 IdP 多不支持 PKCE。
3. **`userInfoTokenHeaderType: raw`**：chagee SSO userinfo 端点要求 `Authorization: <token>`（无 Bearer 前缀）。Casdoor 用 `bearer`。
4. **`jwtPrincipalClaimsMapping` 配置**：manual 模式下 OM 自签 JWT 的 `sub` = `User.name`，建议配 `["username:sub","email:email"]`，让 JwtFilter 从 `sub` 取用户名。若 `User.name = email 前缀`，也可不配 mapping，靠 `jwtPrincipalClaims` 顺序。
5. **`serverUrl` 必须正确**：manual 模式用它推导 OM JWKS URL，错误会导致 JWT 验签失败。
6. **`jwksUri` 留空**：最终设计不使用 IdP JWKS 填充 publicKeyUrls，留空让 OM 用自身 JWKS。
7. **JWT 密钥持久化**：OM 自签 JWT 用 `public_key.der`/`private_key.der`，**Pod 重启会重新生成**，使所有已签发 token（含 bot token）失效。生产必须用持久卷挂载这两个文件（见第 6 节）。

## 5. Helm 配置方式

由于 `conf/openmetadata.yaml` 未暴露 manual 模式环境变量，Helm 集成有三种路径，按推荐度排序：

### 5.1 路径 A（推荐）：API 后置配置 + Bootstrap 用 basic

**思路**：Helm 用 `basic` provider 引导首次启动，部署后用 init Job / helm hook 调用 OM API 写入完整 manual SSO 配置到 DB。

**优点**：完整支持 manual 字段；配置版本化在 helm values；幂等可重跑。

**Bootstrap env（values.yaml）**：

```yaml
env:
  AUTHENTICATION_PROVIDER: "basic"
  AUTHENTICATION_CLIENT_TYPE: "public"
  AUTHENTICATION_PUBLIC_KEYS: '["http://localhost:8585/api/v1/system/config/jwks"]'
  AUTHENTICATION_JWT_PRINCIPAL_CLAIMS: '[email,preferred_username,sub]'
  AUTHENTICATION_JWT_PRINCIPAL_CLAIMS_MAPPING: '[]'
  AUTHORIZER_ADMIN_PRINCIPALS: '[admin]'
  # JWT 密钥持久化（见第 6 节）
```

**Post-install hook（ConfigMap + Job）调用 API**：

```bash
# 等待 server 就绪
until curl -sf http://openmetadata:8585/api/v1/system/config/health; do sleep 5; done

# 用 admin JWT 或 basic 登录拿 token
TOKEN=$(curl -sf -X POST http://openmetadata:8585/api/v1/users/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"admin","password":"<ADMIN_PASSWORD>"}' | jq -r .accessToken)

# PUT manual SSO 配置（payload 见第 7 节）
curl -sf -X PUT http://openmetadata:8585/api/v1/system/config/auth \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d @/etc/config/sso-payload.json
```

**注意**：`PUT /api/v1/system/config/auth` 会触发 `SystemRepository.autoPopulatePublicKeyUrlsIfNeeded`，manual 模式自动把 `publicKeyUrls` 设为 OM JWKS。

### 5.2 路径 B：直接 seed DB

**思路**：用 helm 的 `pre-install` hook 或 init 容器，在 PG 里直接 `INSERT/UPDATE` `openmetadata_settings`。

**优点**：不依赖 server 就绪；最直接。

**缺点**：需精确匹配 OM 内部 JSON 结构；OM 版本升级时结构可能变。

```sql
-- pre-install hook: 先检查是否存在，不存在则插入
INSERT INTO openmetadata_settings (configtype, json, hash)
SELECT 'authenticationConfiguration', '<payload json>'::jsonb, '<hash>'
WHERE NOT EXISTS (
  SELECT 1 FROM openmetadata_settings WHERE configtype='authenticationConfiguration'
);
```

**注意**：`hash` 字段用于配置变更检测，建议留空或与 OM 内部一致。更稳妥用 `UPDATE` + `jsonb_set` 局部修改（见第 8 节 SQL 模板）。

### 5.3 路径 C：patch openmetadata.yaml 暴露 env（需改镜像）

**思路**：在 `conf/openmetadata.yaml` 的 `oidcConfiguration` 下补 manual 字段的环境变量占位符，重新构建镜像，Helm 即可用 env 配置。

**改动示例**（`conf/openmetadata.yaml`）：

```yaml
  oidcConfiguration:
    discoveryMode: ${OIDC_DISCOVERY_MODE:-auto}
    issuer: ${OIDC_ISSUER:-""}
    authorizationEndpoint: ${OIDC_AUTHORIZATION_ENDPOINT:-""}
    tokenEndpoint: ${OIDC_TOKEN_ENDPOINT:-""}
    userInfoEndpoint: ${OIDC_USERINFO_ENDPOINT:-""}
    logoutEndpoint: ${OIDC_LOGOUT_ENDPOINT:-""}
    userInfoTokenHeaderType: ${OIDC_USERINFO_TOKEN_HEADER_TYPE:-bearer}
    # ... 其余现有字段
```

**优点**：纯 env 驱动，Helm 最自然。

**缺点**：需改源码 + 重建镜像；`userInfoFieldMapping`/`displayNameClaim` 是对象/嵌套结构，env 表达不便（需 JSON 字符串）。

**建议**：若要长期维护，补 env 占位符 + 路径 A 的 API 后置配置结合使用。

### 5.4 lakeinsight-helm 实际 chart 结构（必读）

`lakeinsight-helm` 含 `lakeinsight/charts/openmetadata/` 子chart，配置链路为：

```
values.yaml: openmetadata.config.authentication.*
   ↓ secrets.yaml 模板
   生成 {release}-authentication-secret（env vars: AUTHENTICATION_PROVIDER, OIDC_DISCOVERY_URI ...）
   ↓ openmetadata-server-config.yaml 模板
   生成 {release}-server-config ConfigMap（openmetadata.yaml，含 ${ENV:-default} 占位符）
   ↓ deployment.yaml 挂载
   /opt/openmetadata/conf/openmetadata.yaml
```

**关键 gap：chart 未暴露 manual 模式 env。** `secrets.yaml` 的 OIDC 段（仅 emit `OIDC_CLIENT_ID/SECRET/TYPE/SCOPE/DISCOVERY_URI/USE_NONCE/PREFERRED_JWS/RESPONSE_TYPE/PROMPT_TYPE/DISABLE_PKCE/CALLBACK/SERVER_URL/CLIENT_AUTH_METHOD/TENANT/MAX_CLOCK_SKEW/...`）和 `openmetadata-server-config.yaml` 的 `oidcConfiguration` 块都**没有** `OIDC_DISCOVERY_MODE`、`OIDC_AUTHORIZATION_ENDPOINT`、`OIDC_TOKEN_ENDPOINT`、`OIDC_USERINFO_ENDPOINT`、`OIDC_LOGOUT_ENDPOINT`、`OIDC_JWKS_URI`、`OIDC_USERINFO_TOKEN_HEADER_TYPE` 占位符，也没有 `userInfoFieldMapping`/`displayNameClaim`。

**结论：用此 chart 跑 manual 模式，不改 chart 的话只能走路径 A（API 后置）或路径 B（seed DB）。** 若要纯 env 驱动 manual，需改 chart（见 5.6）。

### 5.5 chart 实际 values 结构（基于 lakeinsight-helm）

以下为 `lakeinsight/charts/openmetadata/values.yaml` 中与 OIDC/JWT 相关的实际字段（非泛化示例）：

```yaml
openmetadata:
  config:
    authorizer:
      enabled: true
      className: "org.openmetadata.service.security.DefaultAuthorizer"
      containerRequestFilter: "org.openmetadata.service.security.JwtFilter"
      initialAdmins: ["admin", "001"]          # SSO 登录后需手动设 isAdmin
      allowedEmailRegistrationDomains: ["all"]
      principalDomain: "open-metadata.org"
      enforcePrincipalDomain: false
      useRolesFromProvider: false

    authentication:
      enabled: true
      provider: "custom-oidc"
      providerName: "custom-oidc"               # 登录页按钮文案
      clientType: "confidential"
      clientId: "dmetasoul-client"
      authority: "https://lakeinsight-staging.dmetasoul.com/casdoor"
      callbackUrl: "https://lakeinsight-staging.dmetasoul.com/openmetadata/callback"
      responseType: "id_token"
      enableSelfSignup: true
      enableAutoRedirect: true                  # 生产建议 false
      forceSecureSessionCookie: false           # 反代终止 SSL 时设 true
      tokenValidationAlgorithm: "RS256"
      publicKeys:                               # auto 模式指 IdP JWKS
        - "http://casdoor-svc.lakeinsight.svc:8000/.well-known/jwks"
      jwtPrincipalClaims:                       # Casdoor 实测顺序
        - "email"
        - "name"
        - "displayName"
        - "preferred_username"
        - "username"
        - "sub"
      # jwtPrincipalClaimsMapping: []           # auto 模式留空；manual 模式建议 ["username:sub","email:email"]
      oidcConfiguration:
        enabled: true
        oidcType: "custom-oidc"
        id: "dmetasoul-client"
        secret: "<OIDC_CLIENT_SECRET>"   # 建议改 secretRef
        scope: "openid email profile"           # manual 模式需改 ""
        discoveryUri: "http://casdoor-svc.lakeinsight.svc:8000/.well-known/openid-configuration"
        useNonce: "false"
        preferredJwsAlgorithm: "RS256"
        responseType: "code"
        callbackUrl: "https://lakeinsight-staging.dmetasoul.com/openmetadata/callback"
        serverUrl: "https://lakeinsight-staging.dmetasoul.com/openmetadata"
        clientAuthenticationMethod: "client_secret_basic"   # chagee/manual 用 client_secret_post
        disablePkce: false                       # chagee/manual 用 true
        tenant: "openmetadata"
        maxAge: "0"
        tokenValidity: 3600
        sessionExpiry: 604800
        maxClockSkew: "0"
        customParams: ""
        promptType: ""
      # manual 模式字段在此 chart 中无对应 values 键，也无常量 env 占位符

    jwtTokenConfiguration:
      enabled: true
      rsapublicKeyFilePath: "./conf/public_key.der"    # 镜像内，未持久化！
      rsaprivateKeyFilePath: "./conf/private_key.der"  # 镜像内，未持久化！
      jwtissuer: "open-metadata.org"
      keyId: "Gb389a-9f76-gdjs-a92j-0242bk94356"

    fernetkey:
      value: "<FERNET_KEY>"  # bot token 加密 key，不要把真实 key 写入仓库
      secretRef: ""                                # 建议用 secretRef 覆盖
      secretKey: ""

image:
  repository: swr.cn-southwest-2.myhuaweicloud.com/dmetasoul-repo/openmetadata/server
  tag: "v1.12.9-lakesoul-3"                        # chagee 生产需改 v1.12.9-oidc-fix14（含 fix5 + MCP basePath 修复）
  pullPolicy: "Always"

extraEnvs:                                          # 额外 env 注入点（manual 字段可在此补，但需 chart ConfigMap 有占位符才生效）
   - name: BASE_PATH
     value: /openmetadata/
   - name: SERVER_MAX_REQUEST_HEADER_SIZE
     value: "128KiB"

extraVolumes: []                                    # 可挂 JWT 密钥 Secret
extraVolumeMounts: []                               # 挂载到 /opt/openmetadata/conf
```

### 5.6 chagee 生产 manual 模式：不改 chart 的最小集成步骤

1. **镜像**：`image.tag` 改 `v1.12.9-oidc-fix14`（含 manual 自签 + sendRedirectWithToken 修复 + MCP basePath 修复）。
2. **bootstrap**：`authentication.provider` 暂留 `custom-oidc` + auto 字段（discoveryUri 可填 chagee 的，即使不存在也不影响首次启动），或先用 `basic` 引导。
3. **post-install**：用 helm hook / 手动调 `PUT /api/v1/system/config/auth` 写入第 7.1 节 manual payload（路径 A）。保存时 `publicKeyUrls` 会被自动覆盖为 OM JWKS。
4. **JWT 密钥持久化**：用 `extraVolumes`/`extraVolumeMounts` 挂载 Secret（第 6 节）。
5. **Fernet**：`fernetkey.secretRef` 指向固定 Secret，避免 bot token 加密 key 漂移。
6. **验证**：第 11 节清单。

### 5.7 若要纯 env 驱动 manual（需改 chart）

修改 `lakeinsight/charts/openmetadata/`：

1. `templates/secrets.yaml` 的 OIDC 段补 env：
   ```yaml
   OIDC_DISCOVERY_MODE: {{ .oidcConfiguration.discoveryMode | quote | b64enc }}
   OIDC_ISSUER: {{ .oidcConfiguration.issuer | quote | b64enc }}
   OIDC_AUTHORIZATION_ENDPOINT: {{ .oidcConfiguration.authorizationEndpoint | quote | b64enc }}
   OIDC_TOKEN_ENDPOINT: {{ .oidcConfiguration.tokenEndpoint | quote | b64enc }}
   OIDC_USERINFO_ENDPOINT: {{ .oidcConfiguration.userInfoEndpoint | quote | b64enc }}
   OIDC_LOGOUT_ENDPOINT: {{ .oidcConfiguration.logoutEndpoint | quote | b64enc }}
   OIDC_JWKS_URI: {{ .oidcConfiguration.jwksUri | quote | b64enc }}
   OIDC_USERINFO_TOKEN_HEADER_TYPE: {{ .oidcConfiguration.userInfoTokenHeaderType | quote | b64enc }}
   ```
2. `templates/openmetadata-server-config.yaml` 的 `oidcConfiguration` 块补占位符：
   ```yaml
   discoveryMode: ${OIDC_DISCOVERY_MODE:-auto}
   issuer: ${OIDC_ISSUER:-""}
   authorizationEndpoint: ${OIDC_AUTHORIZATION_ENDPOINT:-""}
   tokenEndpoint: ${OIDC_TOKEN_ENDPOINT:-""}
   userInfoEndpoint: ${OIDC_USERINFO_ENDPOINT:-""}
   logoutEndpoint: ${OIDC_LOGOUT_ENDPOINT:-""}
   jwksUri: ${OIDC_JWKS_URI:-""}
   userInfoTokenHeaderType: ${OIDC_USERINFO_TOKEN_HEADER_TYPE:-bearer}
   ```
3. `userInfoFieldMapping`/`displayNameClaim` 是对象/标量，env 表达不便，建议仍走 API 或 DB。

> 注：上游 `conf/openmetadata.yaml` 同样缺这些占位符（见 OpenMetadata 仓库 `conf/openmetadata.yaml`），改 chart 时可同步向上游对齐。

## 6. JWT 密钥持久化（生产必做）

OM 自签 JWT 与 bot token 都依赖 `conf/` 下的 `public_key.der` / `private_key.der`。chart 默认 `jwtTokenConfiguration.rsapublicKeyFilePath: "./conf/public_key.der"`，文件在镜像 `/opt/openmetadata/conf/` 内，**Pod 重启若镜像层不变则保留，但镜像更新/重建会丢失**，导致：

- 所有用户 SSO token 失效（需重新登录）
- 所有 ingestion-bot token 失效（`loggedInUser` 401 `Public key mismatch`）
- lakesoul lineage collector 读 DB 拿到的 fernet 加密 token 解密后验签失败

**lakeinsight-helm 解决方案（用 chart 现有 `extraVolumes`/`extraVolumeMounts`）**：

```yaml
openmetadata:
  config:
    jwtTokenConfiguration:
      enabled: true
      rsapublicKeyFilePath: "./conf/public_key.der"
      rsaprivateKeyFilePath: "./conf/private_key.der"

extraVolumes:
  - name: jwt-keys
    secret:
      secretName: openmetadata-jwt-keys
      items:
        - key: public_key.der
          path: public_key.der
        - key: private_key.der
          path: private_key.der
extraVolumeMounts:
  - name: jwt-keys
    mountPath: /opt/openmetadata/conf/public_key.der
    subPath: public_key.der
    readOnly: true
  - name: jwt-keys
    mountPath: /opt/openmetadata/conf/private_key.der
    subPath: private_key.der
    readOnly: true
```

> 注意：deployment.yaml 中 `openmetadata-server-config` ConfigMap 以 subPath 挂载 `openmetadata.yaml` 到 `/opt/openmetadata/conf/`，与密钥文件同目录不冲突。用 subPath 挂载单文件可避免覆盖整个 `conf/` 目录。

**生成密钥并建 Secret**（一次性，离线）：

```bash
openssl genrsa -out private.pem 2048
openssl pkcs8 -topk8 -inform PEM -outform DER -in private.pem -out private_key.der -nocrypt
openssl rsa -in private.pem -pubout -outform DER -out public_key.der
rm private.pem
kubectl create secret generic openmetadata-jwt-keys \
  --from-file=public_key.der --from-file=private_key.der
```

**Fernet key 固化**（避免 bot token 加密 key 漂移）：

```yaml
openmetadata:
  config:
    fernetkey:
      value: ""
      secretRef: openmetadata-fernet
      secretKey: fernet-key
```

```bash
kubectl create secret generic openmetadata-fernet \
  --from-literal=fernet-key="$(openssl rand -base64 32)"
```

> Fernet key 一旦固定，DB 中已加密的 bot token 才能稳定解密。若曾用默认 key 加密过 token，换 key 后旧 token 失效，需重新生成 bot token。

## 7. 生产推荐配置（API payload 模板）

### 7.1 chagee 生产（manual 模式，推荐）

`PUT /api/v1/system/config/auth` 的 `authenticationConfiguration` payload：

```json
{
  "clientType": "confidential",
  "provider": "custom-oidc",
  "providerName": "chagee-sso",
  "authority": "https://sso.chagee.com",
  "clientId": "f35dc1bdb1cf4fd7b7cd94d2bc3913f6",
  "callbackUrl": "https://lakehouse.chagee.com/openmetadata/callback",
  "publicKeyUrls": ["https://lakehouse.chagee.com/openmetadata/api/v1/system/config/jwks"],
  "tokenValidationAlgorithm": "RS256",
  "jwtPrincipalClaims": ["email", "name", "preferred_username", "sub"],
  "jwtPrincipalClaimsMapping": ["username:sub", "email:email"],
  "enableSelfSignup": false,
  "enableAutoRedirect": false,
  "forceSecureSessionCookie": true,
  "oidcConfiguration": {
    "id": "f35dc1bdb1cf4fd7b7cd94d2bc3913f6",
    "secret": "<OIDC_CLIENT_SECRET>",
    "scope": "",
    "discoveryMode": "manual",
    "disablePkce": true,
    "clientAuthenticationMethod": "client_secret_post",
    "userInfoTokenHeaderType": "raw",
    "authorizationEndpoint": "https://sso.chagee.com/oauth2/authorize",
    "tokenEndpoint": "https://sso.chagee.com/oauth2/token",
    "userInfoEndpoint": "https://sso.chagee.com/oauth2/userinfo",
    "callbackUrl": "https://lakehouse.chagee.com/openmetadata/callback",
    "serverUrl": "https://lakehouse.chagee.com/openmetadata",
    "responseType": "code",
    "preferredJwsAlgorithm": "RS256",
    "tenant": ""
  },
  "userInfoFieldMapping": {
    "userNameField": "name",
    "displayNameField": "nickname",
    "emailField": "email",
    "userIdField": "sub"
  }
}
```

> `publicKeyUrls` 即使手填，保存时也会被 manual 模式逻辑强制覆盖为 `{serverUrl}/api/v1/system/config/jwks`，可省略。

### 7.2 lakeinsight staging（Casdoor，auto 模式直传 IdP JWT）

Casdoor 有标准 discovery，且 staging 直接用 Casdoor JWT（非 OM 自签），用 auto 模式：

```json
{
  "clientType": "confidential",
  "provider": "custom-oidc",
  "providerName": "lakeinsight-sso",
  "authority": "https://casdoor-svc.lakeinsight.svc:8000",
  "clientId": "<casdoor_client_id>",
  "callbackUrl": "https://lakeinsight-staging.dmetasoul.com/openmetadata/callback",
  "publicKeyUrls": ["https://casdoor-svc.lakeinsight.svc:8000/.well-known/jwks.json"],
  "tokenValidationAlgorithm": "RS256",
  "jwtPrincipalClaims": ["email", "name", "displayName", "preferred_username", "username", "sub"],
  "jwtPrincipalClaimsMapping": [],
  "enableSelfSignup": false,
  "enableAutoRedirect": false,
  "forceSecureSessionCookie": true,
  "oidcConfiguration": {
    "id": "<casdoor_client_id>",
    "secret": "<OIDC_CLIENT_SECRET>",
    "scope": "openid email profile",
    "discoveryMode": "auto",
    "discoveryUri": "https://casdoor-svc.lakeinsight.svc:8000/.well-known/openid-configuration",
    "disablePkce": true,
    "clientAuthenticationMethod": "client_secret_post",
    "callbackUrl": "https://lakeinsight-staging.dmetasoul.com/openmetadata/callback",
    "serverUrl": "https://lakeinsight-staging.dmetasoul.com/openmetadata",
    "responseType": "code",
    "preferredJwsAlgorithm": "RS256",
    "tenant": ""
  }
}
```

> Casdoor 的 `name` claim 含真实用户名（如 `001`），`sub` 是 UUID。`jwtPrincipalClaims` 必须把 `email`/`name` 排在 `sub` 前，否则 `loggedInUser` 会用 UUID 找不到用户。`jwtPrincipalClaimsMapping` 留空 `[]`（实测唯一可用配置）。

## 8. DB 热修 SQL 模板（应急/排障）

当 API 不可用或需快速回滚时，直接改 `openmetadata_settings` 表。**改后需重启 OM**（或等配置缓存刷新）使生效。

### 8.1 查看当前 SSO 配置

```sql
SELECT jsonb_pretty(json)
FROM openmetadata_settings
WHERE configtype = 'authenticationConfiguration';
```

### 8.2 关闭 autoRedirect

```sql
UPDATE openmetadata_settings
SET json = jsonb_set(json, '{enableAutoRedirect}', 'false'::jsonb, true)
WHERE configtype = 'authenticationConfiguration';
```

### 8.3 设置 jwtPrincipalClaims 顺序（Casdoor staging 实测可用）

```sql
UPDATE openmetadata_settings
SET json = jsonb_set(
      jsonb_set(json, '{jwtPrincipalClaimsMapping}', '[]'::jsonb, true),
      '{jwtPrincipalClaims}',
      '["email","name","displayName","preferred_username","username","sub"]'::jsonb,
      true
    )
WHERE configtype = 'authenticationConfiguration';
```

### 8.4 修正 manual 模式 publicKeyUrls 指向 OM JWKS

```sql
UPDATE openmetadata_settings
SET json = jsonb_set(
      json,
      '{publicKeyUrls}',
      '["https://lakehouse.chagee.com/openmetadata/api/v1/system/config/jwks"]'::jsonb,
      true
    )
WHERE configtype = 'authenticationConfiguration';
```

### 8.5 查询用户与 admin 状态

```sql
SELECT name, json->>'email' AS email, json->>'isAdmin' AS is_admin
FROM user_entity
WHERE deleted = false;

-- 设置某用户为 admin
UPDATE user_entity
SET json = jsonb_set(json, '{isAdmin}', 'true'::jsonb)
WHERE name = '001';
```

## 9. 镜像说明

| Tag | 内容 | 状态 |
|-----|------|------|
| `v1.12.9-lakesoul-3` | chart values.yaml 当前默认 tag（staging Casdoor auto） | staging 在用 |
| `v1.12.9-oidc-fix3` | manual 模式 callback 始终自签 OM JWT | 已推 SWR |
| `v1.12.9-oidc-fix4` | refresh 路径也自签 OM JWT | 已推 SWR |
| `v1.12.9-oidc-fix5` | `sendRedirectWithToken` 从 OM JWT `sub` 取用户名，修复 `duplicate key` 错误 | 已推 SWR |
| `v1.12.9-oidc-fix14` | MCP basePath 兼容（`RequestPathUtils` + `/mcp` 与 `/mcp/*` 双映射），MCP 在 `/openmetadata` 前缀下可用 | **已推 SWR，含 OIDC + MCP 全量修复，chagee 生产推荐** |

镜像仓库：`swr.cn-southwest-2.myhuaweicloud.com/dmetasoul-repo/openmetadata/server`

构建/推送流程见 `.claude/skills/build-and-push/SKILL.md`（`/build-and-push <tag>`）。

**环境对照**：

| 环境 | 镜像 tag | 模式 | IdP | publicKeyUrls | MCP |
|------|----------|------|-----|---------------|-----|
| lakeinsight staging | `v1.12.9-lakesoul-3` | auto | Casdoor | Casdoor JWKS | 需升级到 fix14 才能在 `/openmetadata` 前缀下用 |
| chagee 生产（目标） | `v1.12.9-oidc-fix14` | manual | sso.chagee.com | OM JWKS（自动） | 支持 |

> staging 用 `lakesoul-3` 跑 Casdoor auto 可正常登录（Casdoor id_token 是 RS256 JWT，JwtFilter 直验）。chagee 生产因 IdP 返回不透明 token / 无可用 JWKS，必须用 `fix14`（含 fix5 的 manual 自签 + MCP basePath 修复）。



## 10. 排障速查

| 现象 | 根因 | 处置 |
|------|------|------|
| `No session found for refresh` | 前端无有效 JSESSIONID 调 refresh | 噪声，忽略；或检查多副本无 sticky session |
| `No credentials found against session` | callback 后 session 丢失 pac4j credentials | 检查 cookie Path/Domain、反代、sticky session |
| `duplicate key value violates unique constraint "user_entity_email_key"` | `sendRedirectWithToken` 从 email 前缀误提取用户名，与已存在用户冲突 | 部署 fix14（含该修复）；或配 `jwtPrincipalClaimsMapping: ["username:sub","email:email"]` |
| `loggedInUser` 401 `Public key mismatch` | `publicKeyUrls` 指向 IdP JWKS 而非 OM JWKS（manual 模式） | SQL 改 publicKeyUrls 为 OM JWKS（8.4） |
| `loggedInUser` 404，UI 显示 UUID 用户名 | `jwtPrincipalClaims` 把 `sub`(UUID) 排在前面 | 调整顺序，把 `email`/`name` 排前（8.3） |
| `loggedInUser` 401 `Public key mismatch`（bot token，重启后） | JWT 密钥文件重启重新生成 | 持久卷挂载密钥（第 6 节） |
| OIDC 登录页报"用户名或密码无效" | 用户在 Basic Auth 表单登录而非点 SSO 按钮 | 用"Sign in with chagee-sso"按钮 |
| `Circular dependency detected in team hierarchy` WARN | `SubjectContext` 误报，多 group 用户 | 噪声，不阻塞登录，可忽略 |
| ingestion-bot 401，token 变 `fernet:...` | `FERNET_KEY` 存在时 `UserRepository.store` 加密 token，外部读库拿到密文 | 用 OM API 取 token；或 Secret/env 明文；或 Fernet 解密读库 |
| authorize 阶段 `server_error` | PKCE 或 `scope=openid` 被拒 | `disablePkce:true` + `scope:""` |
| token 交换 `server_error` | Nimbus 强制注入 `scope=openid` | 部署含空 scope 修复的镜像（fix3+） |

## 11. 部署后验证清单

```bash
# 1. 健康检查
curl -sf https://lakehouse.chagee.com/openmetadata/api/v1/system/config/health

# 2. 公开 auth 配置（不返回 publicKeyUrls/secret，属正常）
curl -s https://lakehouse.chagee.com/openmetadata/api/v1/system/config/auth | jq

# 3. JWKS 可达
curl -s https://lakehouse.chagee.com/openmetadata/api/v1/system/config/jwks | jq '.keys | length'

# 4. SSO 登录：浏览器访问 /openmetadata/signin → 点 "Sign in with chagee-sso"
#    → 跳 sso.chagee.com → 回调 /callback → 重定向带 id_token
#    解码 id_token：alg=RS256, tokenType=OM_USER, sub=<User.name>

# 5. loggedInUser 200
TOKEN="<redirect 后的 id_token>"
curl -s https://lakehouse.chagee.com/openmetadata/api/v1/users/loggedInUser \
  -H "Authorization: Bearer $TOKEN" | jq '.name, .email, .isAdmin'

# 6. bot token 有效（密钥持久化验证）
BOT_TOKEN="<bot jwt>"
curl -s https://lakehouse.chagee.com/openmetadata/api/v1/users/loggedInUser \
  -H "Authorization: Bearer $BOT_TOKEN" | jq .name
```

## 12. auto vs manual 决策矩阵

| IdP 特征 | 选择 | 理由 |
|----------|------|------|
| 有 `/.well-known/openid-configuration`，id_token 是 RS256 JWT | **auto** | 标准流程，JwtFilter 直接验 IdP token |
| 有 discovery，id_token 是 ES256 | **auto** + `tokenValidationAlgorithm: ES256` | 标准流程，调算法即可 |
| 无 discovery，返回不透明 access_token，无 id_token | **manual** | OM 调 userinfo 取属性 + 自签 JWT |
| 无 discovery，有 id_token 但非 OM 可验（ES256/自定义） | **manual** | 忽略 IdP id_token，OM 自签 |
| 有 discovery 但想统一用 OM JWT（解耦 IdP 密钥轮换） | **manual** + 手填端点 | publicKeyUrls 固定 OM JWKS |

## 12.5 MCP Server 配置（fix14+，基于 /openmetadata basePath）

OpenMetadata 内嵌 MCP（Model Context Protocol）server，支持 Streamable-HTTP 与 SSE 两种传输，供 Cursor 等 MCP 客户端调用。fix14 修复了在非根 basePath（如 `/openmetadata`）下的路径匹配问题。

### 12.5.1 端点地址

| 传输 | 本地（无 basePath） | staging/chagee（basePath `/openmetadata`） |
|------|---------------------|---------------------------------------------|
| Streamable-HTTP | `http://localhost:8585/mcp` | `https://<域名>/openmetadata/mcp` |
| SSE | `http://localhost:8585/mcp/sse` | `https://<域名>/openmetadata/mcp/sse` |

> MCP servlet 注册在 context path 之下（`/mcp` 与 `/mcp/*` 双映射），完整对外路径 = `{basePath}/mcp`。`BASE_PATH` env 决定 basePath（chart `extraEnvs` 中 `BASE_PATH=/openmetadata/`）。

### 12.5.2 启用步骤（顺序敏感）

1. **安装 McpApplication**：UI → Applications → 找到 `McpApplication` → Install。这是 OM "app" 机制，不是默认开启。
2. **重启 server**：MCP servlet 仅在**进程启动时**、且 `McpApplication` 已安装时注册。UI 安装后**必须重启 Pod**，否则 `/mcp` 返回 404/405。
3. **配置 mcpConfiguration**（DB 系统设置）：见 12.5.3。
4. **生成个人访问令牌（PAT）**：UI → Admin → Personal Access Tokens → 生成，用于 MCP 客户端 `Authorization: Bearer <token>`。
5. **验证**：无 token POST `/openmetadata/mcp` 应返回 **401**（servlet 已注册）；带 token 应返回 **200**。若仍 405/404 说明未重启或镜像低于 fix14。

### 12.5.3 mcpConfiguration 系统设置

存储在 `openmetadata_settings` 表（configtype=`mcpConfiguration`），通过 API `PUT /api/v1/system/mcp/config` 或 UI 配置。Schema：`openmetadata-spec/.../configuration/mcpConfiguration.json`。

| 字段 | 默认 | 说明 |
|------|------|------|
| `mcpServerName` | `openmetadata-mcp-server` | MCP server 名称 |
| `mcpServerVersion` | `1.0.0` | 版本 |
| `enabled` | `true` | 启用 MCP |
| `path` | `/api/v1/mcp` | MCP 端点 base path（一般不改） |
| `originValidationEnabled` | `false` | 是否校验客户端 Origin 头 |
| `originHeaderUri` | `http://localhost` | 允许的 Origin URI（**不含 path**，如 `https://lakeinsight-staging.dmetasoul.com`） |
| `baseUrl` | — | **关键**：MCP OAuth 端点基址；未设则回退到系统 OM 公网 URL |
| `allowedOrigins` | `["http://localhost:3000","http://localhost:8585","http://localhost:9090"]` | OAuth 端点 CORS 允许源；**缺失则 CORS 拒绝所有源** |
| `connectTimeout` | `30000` | SSO provider metadata 抓取连接超时（ms） |
| `readTimeout` | `30000` | SSO provider metadata 抓取读超时（ms） |

**baseUrl 解析顺序**（`McpServer.getBaseUrlFromConfig`）：
1. `mcpConfiguration.baseUrl`（DB）
2. 系统 `OpenMetadataBaseUrlConfiguration.openMetadataUrl`（DB，UI 配置的公网 URL）
3. `http://localhost:8585`（开发回退）

> 生产必须显式设 `baseUrl` 或系统 OM 公网 URL 为带 basePath 的公网地址（如 `https://lakehouse.chagee.com/openmetadata`），否则 OAuth metadata 指向 localhost。

### 12.5.4 生产推荐 mcpConfiguration payload

`PUT /api/v1/system/mcp/config`（chagee 生产示例）：

```json
{
  "mcpServerName": "openmetadata-mcp-server",
  "mcpServerVersion": "1.0.0",
  "enabled": true,
  "path": "/api/v1/mcp",
  "originValidationEnabled": false,
  "originHeaderUri": "https://lakehouse.chagee.com",
  "baseUrl": "https://lakehouse.chagee.com/openmetadata",
  "allowedOrigins": [
    "https://lakehouse.chagee.com"
  ],
  "connectTimeout": 30000,
  "readTimeout": 30000
}
```

> `originHeaderUri` 不带 `/openmetadata`（Origin 头一般不含 path）。`baseUrl` 带 basePath。`allowedOrigins` 只列**本平台**实际 MCP 客户端来源，不要跨平台混配；不要用 `*`。

### 12.5.4.1 staging mcpConfiguration payload（对照）

`PUT /api/v1/system/mcp/config`（lakeinsight staging 示例，仅含 staging 域名）：

```json
{
  "mcpServerName": "openmetadata-mcp-server",
  "mcpServerVersion": "1.0.0",
  "enabled": true,
  "path": "/api/v1/mcp",
  "originValidationEnabled": false,
  "originHeaderUri": "https://lakeinsight-staging.dmetasoul.com",
  "baseUrl": "https://lakeinsight-staging.dmetasoul.com/openmetadata",
  "allowedOrigins": [
    "https://lakeinsight-staging.dmetasoul.com"
  ],
  "connectTimeout": 30000,
  "readTimeout": 30000
}
```

> 各环境 `allowedOrigins` 只配自身域名：chagee 生产只放 `https://lakehouse.chagee.com`，staging 只放 `https://lakeinsight-staging.dmetasoul.com`，不要互相混入。

### 12.5.5 Cursor MCP 客户端配置

`~/.cursor/mcp.json`：

```json
{
  "mcpServers": {
    "openmetadata-chagee": {
      "url": "https://lakehouse.chagee.com/openmetadata/mcp",
      "headers": {
        "Authorization": "Bearer <个人访问令牌>"
      }
    }
  }
}
```

本地（无 basePath）：

```json
{
  "mcpServers": {
    "openmetadata-local": {
      "url": "http://localhost:8585/mcp",
      "headers": {
        "Authorization": "Bearer <本地 admin PAT>"
      }
    }
  }
}
```

### 12.5.6 basePath 与 chart 配置

chart 通过 `extraEnvs` 设 `BASE_PATH`：

```yaml
extraEnvs:
   - name: BASE_PATH
     value: /openmetadata/
   - name: SERVER_MAX_REQUEST_HEADER_SIZE
     value: "128KiB"
```

`openmetadata.yaml` 中 `basePath` 与 `server.applicationContextPath` 都读 `BASE_PATH`。MCP servlet 自动挂在该 context path 下，无需额外 MCP 专用 env。

> **Ingress 注意**：若 Pod 内 `POST /openmetadata/mcp` 返回 401/200 但外网仍 404/405，检查 Ingress 是否只转发 `/openmetadata/api/**` 而漏了 `/openmetadata/mcp`。需把 `/openmetadata/mcp` 也路由到 server service。

### 12.5.7 MCP 排障速查

| 现象 | 根因 | 处置 |
|------|------|------|
| `POST /openmetadata/mcp` → 405 | 镜像低于 fix14（路径硬编码 `/mcp`，被 AssetServlet `/*` 吞） | 升级到 `v1.12.9-oidc-fix14` |
| 安装 McpApplication 后仍 404/405 | servlet 仅启动时注册，未重启 | 重启 server Pod |
| `MCP configuration not available. CORS will reject all origins` | DB 无 `mcpConfiguration` | `PUT /api/v1/system/mcp/config` 写入 12.5.4 payload |
| `Base URL retrieved from system settings: http://localhost:8585` | 未配 `mcpConfiguration.baseUrl` 与系统 OM 公网 URL | 配 `baseUrl` 为带 basePath 的公网地址 |
| Cursor 连接失败但 Pod 内 200 | Ingress 未转发 `/openmetadata/mcp` | Ingress 增加 `/openmetadata/mcp` 路由 |
| 401 Unauthorized | 未带 token 或 token 失效 | 生成 PAT，配 `Authorization: Bearer <token>` |
| Origin 校验失败 | `originValidationEnabled=true` 但客户端 Origin 不在 `originHeaderUri` | 关校验或补正确的 Origin（不含 path） |

### 12.5.8 MCP 相关文件

| 区域 | 路径 |
|------|------|
| MCP 模块 | `openmetadata-mcp/` |
| Servlet 注册 + baseUrl | `openmetadata-mcp/src/main/java/org/openmetadata/mcp/McpServer.java` |
| basePath 路径剥离 | `openmetadata-mcp/src/main/java/org/openmetadata/mcp/server/transport/RequestPathUtils.java` |
| MCP 配置 schema | `openmetadata-spec/src/main/resources/json/schema/configuration/mcpConfiguration.json` |
| Operator 文档 | `openmetadata-ui/src/main/resources/ui/public/locales/en-US/Applications/McpApplication.md` |
| basePath 修复计划 | `docs/superpowers/plans/2026-07-23-mcp-basepath-fix.md` |

## 13. 相关文件索引

### OpenMetadata 仓库（本仓库）

| 区域 | 路径 |
|------|------|
| 设计文档 | `docs/custom-oidc-manual-discovery-design.md` |
| 集成指南（本文档） | `docs/lakeinsight-helm-oidc-integration.md` |
| OIDC schema | `openmetadata-spec/src/main/resources/json/schema/security/client/oidcClientConfig.json` |
| Auth schema | `openmetadata-spec/src/main/resources/json/schema/configuration/authenticationConfiguration.json` |
| Bootstrap 配置 | `conf/openmetadata.yaml`（`authenticationConfiguration` 段，未含 manual env 占位符） |
| 回调处理 | `openmetadata-service/src/main/java/org/openmetadata/service/security/AuthenticationCodeFlowHandler.java` |
| Userinfo 抓取 | `openmetadata-service/src/main/java/org/openmetadata/service/security/UserInfoFetcher.java` |
| publicKeyUrls 自动填充 | `openmetadata-service/src/main/java/org/openmetadata/service/jdbi3/SystemRepository.java` |
| 校验器 | `openmetadata-service/src/main/java/org/openmetadata/service/security/auth/validator/CustomOidcValidator.java` |
| displayName | `openmetadata-service/src/main/java/org/openmetadata/service/security/SecurityUtil.java` |
| 前端表单 | `openmetadata-ui/src/main/resources/ui/src/components/SettingsSso/SSOConfigurationForm/SSOConfigurationForm.tsx` |
| 前端常量 | `openmetadata-ui/src/main/resources/ui/src/constants/SSO.constant.ts` |
| Operator 文档 | `openmetadata-ui/src/main/resources/ui/public/locales/en-US/SSO/customOidcSSOClientConfig.md` |
| 镜像构建 | `.claude/skills/build-and-push/SKILL.md` |
| MCP servlet 注册 + baseUrl | `openmetadata-mcp/src/main/java/org/openmetadata/mcp/McpServer.java` |
| MCP basePath 路径剥离 | `openmetadata-mcp/src/main/java/org/openmetadata/mcp/server/transport/RequestPathUtils.java` |
| MCP 配置 schema | `openmetadata-spec/src/main/resources/json/schema/configuration/mcpConfiguration.json` |
| MCP Operator 文档 | `openmetadata-ui/src/main/resources/ui/public/locales/en-US/Applications/McpApplication.md` |
| MCP basePath 修复计划 | `docs/superpowers/plans/2026-07-23-mcp-basepath-fix.md` |

### lakeinsight-helm 仓库（`~/IdeaProjects/dmetasoul/lakeinsight-helm`，只读参考）

| 区域 | 路径 |
|------|------|
| openmetadata 子chart | `lakeinsight/charts/openmetadata/` |
| chart 默认 values | `lakeinsight/charts/openmetadata/values.yaml`（`openmetadata.config.authentication` 段） |
| env 生成模板 | `lakeinsight/charts/openmetadata/templates/secrets.yaml`（OIDC env 段，**未含 manual 字段**） |
| openmetadata.yaml 生成 | `lakeinsight/charts/openmetadata/templates/openmetadata-server-config.yaml`（`oidcConfiguration` 块，**未含 manual env 占位符**） |
| Deployment 模板 | `lakeinsight/charts/openmetadata/templates/deployment.yaml`（`extraEnvs`/`extraVolumes`/`extraVolumeMounts` 注入点） |
| JWT 配置 | `openmetadata.config.jwtTokenConfiguration`（`rsapublicKeyFilePath`/`rsaprivateKeyFilePath`） |
| Fernet 配置 | `openmetadata.config.fernetkey`（`value`/`secretRef`） |

> **集成 agent 注意**：修改 lakeinsight-helm 需在该仓库独立进行，本仓库不改动它。本指南仅提供配置参数与 chart gap 分析。

## 14. 已知遗留项

| 项 | 说明 |
|----|------|
| JwtFilter OM-JWT 短路 | 当前需靠 `jwtPrincipalClaimsMapping` 配置；可加 `tokenType` 检测实现零配置 |
| Organization team 循环依赖 WARN | 误报，不阻塞 |
| JWT 密钥文件持久化 | 需 Helm 持久卷支持（见第 6 节） |
| Bot token Fernet vs 外部读库 | 建议 collector 用 Secret/env 明文 JWT |
| `conf/openmetadata.yaml` 暴露 manual env | 上游未做，需补占位符才能纯 env 驱动 manual |
| lakeinsight-helm chart 未暴露 manual env | `secrets.yaml` + `openmetadata-server-config.yaml` 缺 manual 字段，需改 chart 或走 API 后置（见 5.4–5.7） |
| chart values 中 `oidcConfiguration.secret` 明文 | 建议改 `secretRef` 引用 K8s Secret |
| staging `enableAutoRedirect: true` | 生产建议 false，避免排障困难 |
| MCP 需重启才注册 | `McpApplication` 安装后必须重启 server Pod，UI 安装不会热挂 servlet |
| MCP `mcpConfiguration` 需手动配 | DB 默认无该设置，缺失则 CORS 拒绝所有源 + baseUrl 回退 localhost |
| MCP Ingress 路由 | 需确保 `/openmetadata/mcp` 被转发，不能只转发 `/openmetadata/api/**` |
| staging 镜像低于 fix14 | `v1.12.9-lakesoul-3` 无 MCP basePath 修复，`/openmetadata/mcp` 会 405 |

## 15. 集成 agent 行动清单

1. **确认目标环境**：chagee 生产（manual + fix14）还是 staging（auto + lakesoul-3）。
2. **镜像**：chagee 生产设 `image.tag: v1.12.9-oidc-fix14`（含 OIDC fix5 + MCP basePath 修复）。
3. **JWT 密钥**：生成并建 `openmetadata-jwt-keys` Secret，用 `extraVolumes`/`extraVolumeMounts` 挂载（第 6 节）。
4. **Fernet**：建 `openmetadata-fernet` Secret，`fernetkey.secretRef` 引用。
5. **SSO 配置**：
   - staging auto：直接在 values.yaml 配 `openmetadata.config.authentication.*`（chart 已支持）。
   - chagee manual：不改 chart 则走 API 后置（路径 A，第 7.1 节 payload）；要纯 env 则改 chart（5.7）。
6. **publicKeyUrls**：manual 模式保存时自动覆盖为 OM JWKS，无需手填；auto 模式填 IdP JWKS。
7. **jwtPrincipalClaims**：Casdoor 用 `["email","name","displayName","preferred_username","username","sub"]`；chagee manual 自签 JWT 用 `["email","name","preferred_username","sub"]` + mapping `["username:sub","email:email"]`。
8. **enableAutoRedirect**：生产 false。
9. **forceSecureSessionCookie**：反代终止 SSL 时 true。
10. **MCP（若需要）**：
    - 镜像须 ≥ fix14。
    - `extraEnvs` 设 `BASE_PATH=/openmetadata/`（chart 已有）。
    - 部署后 UI 安装 `McpApplication`，**重启 server Pod**。
    - `PUT /api/v1/system/mcp/config` 写入 12.5.4 payload（`baseUrl` 带 basePath，`allowedOrigins` 列实际源）。
    - Ingress 确认 `/openmetadata/mcp` 路由到 server service。
    - 生成 PAT，配 Cursor `mcp.json`（12.5.5）。
11. **验证**：第 11 节清单 + MCP 探活（无 token 401 / 带 token 200）。

