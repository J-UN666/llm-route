# 交付与部署

本机运行见 [README](../README.md)。发布包中的 `release.json` 记录提交、数据版本和文件 SHA-256。

## 手动启动后端

```sh
git clone https://github.com/J-UN666/llm-route.git
cd llm-route
```

如果使用源码包，解压后进入包含 `backend` 和 `web` 的目录即可。

所有命令从仓库根目录执行。安装 JDK 21，两个客户端可以共用同一个后端。

**演示模式**无需密钥。macOS / Linux 执行

```sh
./backend/mvnw -f backend/pom.xml -Dspring-boot.run.profiles=demo spring-boot:run
```

Windows PowerShell 执行

```powershell
.\backend\mvnw.cmd -f backend/pom.xml "-Dspring-boot.run.profiles=demo" spring-boot:run
```

**真实服务**先按[配置真实服务](#配置真实服务)填写高德 Web 服务 Key。自然语言问路另需模型配置。停止演示后端后，macOS / Linux 执行

```sh
./backend/mvnw -f backend/pom.xml spring-boot:run
```

Windows PowerShell 执行

```powershell
.\backend\mvnw.cmd -f backend/pom.xml spring-boot:run
```

## 配置真实服务

此配置仅用于手动启动。已有配置时直接编辑，保留原有参数。

macOS / Linux

```sh
cp -n backend/application-local.example.properties backend/application-local.properties
```

Windows PowerShell

```powershell
if (!(Test-Path .\backend\application-local.properties)) {
  Copy-Item .\backend\application-local.example.properties .\backend\application-local.properties
}
notepad .\backend\application-local.properties
```

在 `backend/application-local.properties` 替换对应配置值。普通路线只填第一项，未启用的项保留模板默认值。保存后按对应指南重启后端，使用「默认服务」。

```properties
amap.web-service-key=你的高德Web服务Key
# 可选：高德 Web端（JS API）2.0 密钥，用于网页端在线底图
amap.js-key=你的高德Web端JS_Key
amap.js-security-code=你的高德安全密钥
assistant.llm.base-url=https://api.deepseek.com
assistant.llm.api-key=你的DeepSeek_API_Key
assistant.llm.model=deepseek-flash
```

`application-local.properties` 已被 Git 忽略。高德 Web 服务 Key、模型 Key 和高德 JS 安全密钥保存在本机配置或服务端环境中。网页联网时可使用免 Key 的 OpenFreeMap 矢量地图，也可配置高德 Web端（JS API）Key，安全密钥由后端代理使用。[高德开放平台](https://console.amap.com/dev/key/app) · [DeepSeek API 配置](https://api-docs.deepseek.com/)

## 制品

```bash
python3 tools/package_release.py demo --output release/demo-v2
python3 tools/package_release.py backend --output release/backend-v1
python3 tools/package_release.py lan --api-base http://192.168.1.100:8080 --output release/lan-v1
python3 tools/package_release.py wechat --api-base https://api.example.com --app-id "$WECHAT_APP_ID" --output release/wechat-v1
```

构建新版离线包后用 `python3 tools/run_demo.py --bundle release/demo-v2` 启动。只拿到压缩包时先解包，再运行包内的 `run_demo.py`。日志和本地会话数据库默认放在制品目录下的 `.state/`，也可用 `--state` 指定权限为 0700 的目录。复用同一目录可恢复已有会话。要更改演示端口，构建时指定相同端口的 `--api-base`，使小程序和后端地址一致。

局域网包填写后端电脑的 IPv4。体验包填写团队的 AppID 和公开 HTTPS 域名。小程序后台登记同一合法请求域名，由有权限的开发者上传体验版，并给测试成员开通权限。

小程序可在「设置 → 服务配置」选择默认托管或个人服务。个人 Key 需要 HTTPS，匿名配置会话创建后有效 30 分钟，服务端重启后失效。只验证高德 Web 服务 Key 即可查普通路线。模型由应用列出的 DeepSeek 官方模型中选择。应用关闭后需要重新验证。局域网 HTTP 和离线演示继续使用各自的默认服务。

体验环境使用随包 Nginx 模板在 HTTPS 入口终止 TLS，并由本机反代设置 `X-Forwarded-Proto`。Java 服务监听回环地址。浏览器访问同一 HTTPS 域名下的 `/web/index.html`，网页、地点搜索、行程和个人 Key 配置共用后端。

## 本机演示个人 Key

在 macOS 的仓库根目录执行：

```bash
python3 tools/run_personal_demo.py
```

首次按提示确认安装或使用 `mkcert`，并在系统提示中确认信任本机开发证书。证书保存在已忽略的 `.local-https/`，后续可复用。首次构建需要 Maven 和 npm 依赖。启动器会构建小程序，然后启动 `https://127.0.0.1:8443` 并打开微信开发者工具。

微信开发者工具默认使用内置底图。使用正式 AppID 的模拟器项目可以点「腾讯底图」验证在线瓦片。网页离线底图和小程序的城市与全程视图共用成都主要道路、河流和地名数据，支持深浅色。小程序真机可以在腾讯底图与离线底图之间切换。底图数据源和版本记录在 `web/data/chengdu-basemap.json`，可用 `tools/build_chengdu_basemap.py` 从 OpenFreeMap 公共瓦片重新生成。 [OpenFreeMap](https://openfreemap.org/) · [OpenStreetMap 数据许可](https://www.openstreetmap.org/copyright)

小程序导入 `release/personal-key/mp-weixin`，首次可选择「测试号」和「不使用云服务」。网页打开 [本机演示](https://127.0.0.1:8443/web/index.html)。两端都可在服务设置中验证个人 Key。命令加 `--web` 可只启动网页。按 `Ctrl+C` 停止演示。会话存于本机数据库。

## 在应用内输入个人 Key

在网页或小程序的服务设置里输入 Key 时，后端须使用受信 HTTPS。Windows [安装 mkcert](https://github.com/FiloSottile/mkcert#windows) 后，首次运行以下命令生成并信任本机证书。

```powershell
mkcert -install
New-Item -ItemType Directory -Force .local-https | Out-Null
mkcert -pkcs12 -p12-file .local-https/windows-localhost.p12 127.0.0.1 localhost
```

停止原来的 HTTP 后端，在仓库根目录启动 HTTPS 后端。这里的 `changeit` 是 mkcert 生成的本机证书文件密码。

```powershell
$env:SERVER_PORT = '8443'
$env:SERVER_SSL_ENABLED = 'true'
$env:SERVER_SSL_KEY_STORE = 'file:./.local-https/windows-localhost.p12'
$env:SERVER_SSL_KEY_STORE_TYPE = 'PKCS12'
$env:SERVER_SSL_KEY_STORE_PASSWORD = 'changeit'
.\backend\mvnw.cmd -f backend/pom.xml spring-boot:run
```

访问 [HTTPS 网页](https://127.0.0.1:8443/web/index.html)，在「服务设置」验证高德和 DeepSeek Key。小程序在另一个 PowerShell 窗口把 `VITE_API_BASE_URL` 改成 `https://127.0.0.1:8443` 后重新构建，再在「设置 → 服务配置 → 个人配置」验证自己的 Key。

## 数据库

源码和后端包默认使用嵌入式 H2。首次启动自动创建并迁移数据库。普通启动和本机 HTTPS 共用用户目录下的 `.zhixing/conversations.mv.db`。设置 `ZHIXING_CONVERSATION_DB_PATH` 可指定文件路径，路径末尾省略 `.mv.db`。数据库由运行中的后端打开，切换文件前先停止该后端。

Git 同步 [H2 迁移脚本](../backend/src/main/resources/db/local/)，各电脑上的会话文件由 Git 忽略。会话可在最近更新后的 30 天内恢复。

### 旧版 MySQL 兼容

启用地铁偏好前请迁移到 V4，扩展会话和行程记录的偏好枚举。本地 H2 无需手动迁移。

如需运行已有的 MySQL 部署，可显式配置 `DB_URL`、`DB_USER` 和 `DB_PASSWORD`。部署和迁移可复用已有的项目库与最小权限账号。下例适用于后端和 MySQL 部署在同一台服务器。

```sql
CREATE DATABASE llmroute CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs;
CREATE USER 'llmroute_migration'@'127.0.0.1' IDENTIFIED BY '替换为迁移账号密码';
CREATE USER 'llmroute_app'@'127.0.0.1' IDENTIFIED BY '替换为运行账号密码';
GRANT ALL ON llmroute.* TO 'llmroute_migration'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE ON llmroute.* TO 'llmroute_app'@'127.0.0.1';
```

通过环境变量 `MIGRATION_DB_URL`、`MIGRATION_DB_USER` 和 `MIGRATION_DB_PASSWORD` 指定迁移连接。同台云服务器的 JDBC 地址示例为 `jdbc:mysql://127.0.0.1:3306/llmroute?connectionTimeZone=UTC`。本机后端应使用已授权的私网连接、SSH 转发或带 TLS 的数据库地址。源码用 `./backend/mvnw -f backend/pom.xml flyway:migrate`，发布包用 `java -jar backend.jar --migrate`。运行服务时使用 `llmroute_app`。生产和测试环境分别使用独立库。

## 测试部署

1. 把后端包解压到 `/srv/zhixing/releases/<版本>`。备份测试库并验证备份可恢复，再迁移到当前版本。
2. 安装包内的 `deploy/runtime.env.example` 为 `/etc/zhixing/runtime.env`，权限 0600。填入运行账号、高德 Web 服务 Key 和模型配置。
3. 将 `/srv/zhixing/current` 指向该制品。用 `zhixing` 服务账号运行包内的 systemd 模板，执行 `systemctl daemon-reload` 和 `systemctl enable --now zhixing`。
4. 配置 Nginx 模板中的域名和受信证书。执行 `nginx -t` 后重载，依次访问 `/actuator/health/liveness`、`/actuator/health/journeys` 和 `/actuator/health/chat`。
5. 运行 `python3 smoke_delivery.py https://实际域名 --live`。普通行程可用 `--live --form-only` 单独验证。真机复测时记录构建版本和请求 ID。

探针检查配置和数据库结构，上游服务通过实际请求验证。更新失败时将 `current` 切回上一版制品并重启。回滚前需确认旧版本能读取已有会话中的地铁偏好。涉及不兼容迁移时在独立库验证备份恢复，再切换连接。

云端会话、消息和行程快照保留 30 天。临时会话仅在当前进程中保存，空闲 30 分钟或后端重启后失效。维护账号按批在同一事务中清理，依次删除 `conversation_turn`、`journey_query`、`conversation_message` 和 `conversation`。

## 路线数据

接驳数据覆盖六个楼外起点和六个出校点，校园步行耗时按 1.33 m/s 计算。位置、轨迹与来源见 [地点数据](../backend/src/main/resources/data/application-places.json)和[接驳数据](../backend/src/main/resources/data/campus-connectors.json)。

## 测试与发布

```bash
./backend/mvnw -f backend/pom.xml verify
npm --prefix frontend ci
npm --prefix frontend run type-check
node tools/test.js
```

普通路线就绪检查用 `/actuator/health/journeys`，默认聊天配置检查用 `/actuator/health/chat`。使用默认服务进行真实 API 冒烟时，运行 `python3 tools/smoke_delivery.py --live`。局域网真机调试和体验发布见 [部署与发布](#制品)。
